//go:build windows && (amd64 || arm64)

package wfp

import (
	"errors"
	"fmt"
	"runtime"
	"sync"
	"unsafe"

	"golang.org/x/sys/windows"
)

var (
	modfwpuclnt                   = windows.NewLazySystemDLL("fwpuclnt.dll")
	procFwpmEngineOpen0           = modfwpuclnt.NewProc("FwpmEngineOpen0")
	procFwpmEngineClose0          = modfwpuclnt.NewProc("FwpmEngineClose0")
	procFwpmTransactionBegin0     = modfwpuclnt.NewProc("FwpmTransactionBegin0")
	procFwpmTransactionCommit0    = modfwpuclnt.NewProc("FwpmTransactionCommit0")
	procFwpmTransactionAbort0     = modfwpuclnt.NewProc("FwpmTransactionAbort0")
	procFwpmSubLayerAdd0          = modfwpuclnt.NewProc("FwpmSubLayerAdd0")
	procFwpmFilterAdd0            = modfwpuclnt.NewProc("FwpmFilterAdd0")
	procFwpmGetAppIdFromFileName0 = modfwpuclnt.NewProc("FwpmGetAppIdFromFileName0")
	procFwpmFreeMemory0           = modfwpuclnt.NewProc("FwpmFreeMemory0")
)

// Layer and condition keys (fwpmu.h).
var (
	layerALEAuthConnectV4 = windows.GUID{Data1: 0xc38d57d1, Data2: 0x05a7, Data3: 0x4c33, Data4: [8]byte{0x90, 0x4f, 0x7f, 0xbc, 0xee, 0xe6, 0x0e, 0x82}}
	layerALEAuthConnectV6 = windows.GUID{Data1: 0x4a72393b, Data2: 0x319f, Data3: 0x44bc, Data4: [8]byte{0x84, 0xc3, 0xba, 0x54, 0xdc, 0xb3, 0xb6, 0xb4}}
	conditionALEAppID     = windows.GUID{Data1: 0xd78e1e87, Data2: 0x8644, Data3: 0x4ea5, Data4: [8]byte{0x94, 0x37, 0xd8, 0x09, 0xec, 0xef, 0xc9, 0x71}}
)

const (
	rpcCAuthnWinNT             = 10         // RPC_C_AUTHN_WINNT
	sessionFlagDynamic         = 0x00000001 // FWPM_SESSION_FLAG_DYNAMIC
	filterFlagClearActionRight = 0x00000008 // FWPM_FILTER_FLAG_CLEAR_ACTION_RIGHT
	actionPermit               = 0x00001002 // FWP_ACTION_PERMIT
	dataUint8                  = 1          // FWP_UINT8
	dataByteBlob               = 12         // FWP_BYTE_BLOB_TYPE
	matchEqual                 = 0          // FWP_MATCH_EQUAL

	// The sublayer is evaluated before Windows Defender Firewall's.
	sublayerWeight = 0xfff0
	filterWeight   = 15 // the highest automatic weight within the sublayer
)

// The structures below follow fwptypes.h/fwpmtypes.h on 64-bit Windows.

type displayData struct {
	name        *uint16
	description *uint16
}

type byteBlob struct {
	size uint32
	data *byte
}

type session struct {
	sessionKey     windows.GUID
	displayData    displayData
	flags          uint32
	txnWaitTimeout uint32
	processID      uint32
	sid            *windows.SID
	username       *uint16
	kernelMode     int32
}

type sublayer struct {
	subLayerKey  windows.GUID
	displayData  displayData
	flags        uint32
	providerKey  *windows.GUID
	providerData byteBlob
	weight       uint16
}

type value struct {
	typ uint32
	val uintptr // a union of scalars and pointers
}

type condition struct {
	fieldKey  windows.GUID
	matchType uint32
	value     value
}

type action struct {
	typ        uint32
	filterType windows.GUID
}

type filter struct {
	filterKey           windows.GUID
	displayData         displayData
	flags               uint32
	providerKey         *windows.GUID
	providerData        byteBlob
	layerKey            windows.GUID
	subLayerKey         windows.GUID
	weight              value
	numFilterConditions uint32
	filterCondition     *condition
	action              action
	_                   [4]byte      // the union below is 8-byte aligned
	providerContextKey  windows.GUID // union with rawContext
	reserved            *windows.GUID
	filterID            uint64
	effectiveWeight     value
}

func init() {
	// Catch a layout mistake at start-up rather than in the kernel.
	if unsafe.Sizeof(filter{}) != 200 || unsafe.Offsetof(filter{}.providerContextKey) != 152 ||
		unsafe.Sizeof(condition{}) != 40 || unsafe.Sizeof(session{}) != 72 || unsafe.Sizeof(sublayer{}) != 72 {
		panic("wfp: structure layout does not match Windows")
	}
}

func call(p *windows.LazyProc, args ...uintptr) error {
	r, _, _ := p.Call(args...)
	if r != 0 {
		return fmt.Errorf("%s: %w", p.Name, windows.Errno(r))
	}
	return nil
}

// Permit keeps the filters in place until Close.
type Permit struct {
	once   sync.Once
	engine windows.Handle
}

// Close removes the filters.
func (p *Permit) Close() error {
	var err error
	p.once.Do(func() { err = call(procFwpmEngineClose0, uintptr(p.engine)) })
	return err
}

// PermitProgram lets outgoing connections of the program at path
// (normally the running noverd.exe) through every lower-weight filter,
// including Windows Defender Firewall block rules, until the Permit is
// closed. name labels the filters for tools like netsh wfp show filters.
func PermitProgram(path, name string) (*Permit, error) {
	if path == "" {
		return nil, errors.New("no program")
	}
	pathW, err := windows.UTF16PtrFromString(path)
	if err != nil {
		return nil, err
	}
	nameW, err := windows.UTF16PtrFromString(name)
	if err != nil {
		return nil, err
	}
	var appID *byteBlob
	if err := call(procFwpmGetAppIdFromFileName0, uintptr(unsafe.Pointer(pathW)), uintptr(unsafe.Pointer(&appID))); err != nil {
		return nil, err
	}
	defer procFwpmFreeMemory0.Call(uintptr(unsafe.Pointer(&appID)))

	sess := session{displayData: displayData{name: nameW}, flags: sessionFlagDynamic}
	var engine windows.Handle
	if err := call(procFwpmEngineOpen0, 0, rpcCAuthnWinNT, 0, uintptr(unsafe.Pointer(&sess)), uintptr(unsafe.Pointer(&engine))); err != nil {
		return nil, err
	}
	p := &Permit{engine: engine}
	ok := false
	defer func() {
		if !ok {
			p.Close()
		}
	}()
	if err := call(procFwpmTransactionBegin0, uintptr(engine), 0); err != nil {
		return nil, err
	}
	committed := false
	defer func() {
		if !committed {
			procFwpmTransactionAbort0.Call(uintptr(engine))
		}
	}()
	key, err := windows.GenerateGUID()
	if err != nil {
		return nil, err
	}
	sl := sublayer{subLayerKey: key, displayData: displayData{name: nameW}, weight: sublayerWeight}
	if err := call(procFwpmSubLayerAdd0, uintptr(engine), uintptr(unsafe.Pointer(&sl)), 0); err != nil {
		return nil, err
	}
	cond := condition{fieldKey: conditionALEAppID, matchType: matchEqual,
		value: value{typ: dataByteBlob, val: uintptr(unsafe.Pointer(appID))}}
	for _, layer := range []windows.GUID{layerALEAuthConnectV4, layerALEAuthConnectV6} {
		f := filter{
			displayData: displayData{name: nameW},
			flags:       filterFlagClearActionRight,
			layerKey:    layer, subLayerKey: key,
			weight:              value{typ: dataUint8, val: filterWeight},
			numFilterConditions: 1, filterCondition: &cond,
			action: action{typ: actionPermit},
		}
		var id uint64
		err := call(procFwpmFilterAdd0, uintptr(engine), uintptr(unsafe.Pointer(&f)), 0, uintptr(unsafe.Pointer(&id)))
		runtime.KeepAlive(&f)
		if err != nil {
			return nil, err
		}
	}
	runtime.KeepAlive(&cond)
	if err := call(procFwpmTransactionCommit0, uintptr(engine)); err != nil {
		return nil, err
	}
	committed, ok = true, true
	return p, nil
}
