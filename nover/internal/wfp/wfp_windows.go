//go:build windows && (amd64 || arm64)

package wfp

import (
	"encoding/binary"
	"errors"
	"fmt"
	"runtime"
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
	procFwpmSubLayerGetByKey0     = modfwpuclnt.NewProc("FwpmSubLayerGetByKey0")
	procFwpmSubLayerDeleteByKey0  = modfwpuclnt.NewProc("FwpmSubLayerDeleteByKey0")
	procFwpmFilterAdd0            = modfwpuclnt.NewProc("FwpmFilterAdd0")
	procFwpmFilterGetByKey0       = modfwpuclnt.NewProc("FwpmFilterGetByKey0")
	procFwpmFilterDeleteByKey0    = modfwpuclnt.NewProc("FwpmFilterDeleteByKey0")
	procFwpmGetAppIdFromFileName0 = modfwpuclnt.NewProc("FwpmGetAppIdFromFileName0")
	procFwpmFreeMemory0           = modfwpuclnt.NewProc("FwpmFreeMemory0")
)

// Layer and condition keys (fwpmu.h).
var (
	layerALEAuthConnectV4 = windows.GUID{Data1: 0xc38d57d1, Data2: 0x05a7, Data3: 0x4c33, Data4: [8]byte{0x90, 0x4f, 0x7f, 0xbc, 0xee, 0xe6, 0x0e, 0x82}}
	layerALEAuthConnectV6 = windows.GUID{Data1: 0x4a72393b, Data2: 0x319f, Data3: 0x44bc, Data4: [8]byte{0x84, 0xc3, 0xba, 0x54, 0xdc, 0xb3, 0xb6, 0xb4}}
	conditionALEAppID     = windows.GUID{Data1: 0xd78e1e87, Data2: 0x8644, Data3: 0x4ea5, Data4: [8]byte{0x94, 0x37, 0xd8, 0x09, 0xec, 0xef, 0xc9, 0x71}}
	conditionLocalAddr    = windows.GUID{Data1: 0xd9ee00de, Data2: 0xc1ef, Data3: 0x4617, Data4: [8]byte{0xbf, 0xe3, 0xff, 0xd8, 0xf5, 0xa0, 0x89, 0x57}}
	conditionRemoteAddr   = windows.GUID{Data1: 0xb235ae9a, Data2: 0x1d64, Data3: 0x49b8, Data4: [8]byte{0xa4, 0x4c, 0x5f, 0xf3, 0xd9, 0x09, 0x50, 0x45}}
	conditionALEUserID    = windows.GUID{Data1: 0xaf043a0a, Data2: 0xb34d, Data3: 0x4f86, Data4: [8]byte{0x97, 0x9c, 0xc9, 0x03, 0x71, 0xaf, 0x6e, 0x66}}
)

// permitUsers is who the permit applies to, as a security descriptor whose
// "create child" right is FWP_ACTRL_MATCH_FILTER: LocalSystem (the noverd
// service) and elevated administrators (who could remove the filters
// anyway). A program a user starts from noverd.exe without elevation does
// not match, so it cannot be used to get past the kill switch.
// (A variable so the tests can tell its effect apart; "" leaves the
// condition out.)
var permitUsers = "O:SYG:SYD:(A;;CC;;;SY)(A;;CC;;;BA)"

// NOVER's objects have fixed keys, so a later run (or `noverd cleanup`)
// finds them.
var (
	sublayerKey = windows.GUID{Data1: 0x0fb309f8, Data2: 0x2789, Data3: 0x4baf, Data4: [8]byte{0x87, 0x78, 0xf9, 0x2b, 0x29, 0xe7, 0x5e, 0xe8}}
	permitV4Key = windows.GUID{Data1: 0xfc4da811, Data2: 0x5f33, Data3: 0x4dd7, Data4: [8]byte{0xb1, 0xff, 0x4f, 0x76, 0x48, 0x13, 0x14, 0x16}}
	permitV6Key = windows.GUID{Data1: 0x542d8570, Data2: 0x0aac, Data3: 0x43e6, Data4: [8]byte{0x94, 0xc7, 0xc7, 0x24, 0x65, 0x9a, 0x79, 0x6e}}
	blockV4Key  = windows.GUID{Data1: 0xd21d925f, Data2: 0x74ce, Data3: 0x4151, Data4: [8]byte{0x8b, 0x59, 0x2b, 0x98, 0x7a, 0x94, 0xd0, 0xd1}}
	blockV6Key  = windows.GUID{Data1: 0x828c798c, Data2: 0xcecc, Data3: 0x48b9, Data4: [8]byte{0x8b, 0xe9, 0x75, 0x28, 0x99, 0xcd, 0x98, 0x83}}
	filterKeys  = []*windows.GUID{&permitV4Key, &permitV6Key, &blockV4Key, &blockV6Key}
)

const (
	rpcCAuthnWinNT             = 10         // RPC_C_AUTHN_WINNT
	sublayerFlagPersistent     = 0x00000001 // FWPM_SUBLAYER_FLAG_PERSISTENT
	filterFlagPersistent       = 0x00000001 // FWPM_FILTER_FLAG_PERSISTENT
	filterFlagClearActionRight = 0x00000008 // FWPM_FILTER_FLAG_CLEAR_ACTION_RIGHT
	actionBlock                = 0x00001001 // FWP_ACTION_BLOCK
	actionPermit               = 0x00001002 // FWP_ACTION_PERMIT
	dataUint8                  = 1          // FWP_UINT8
	dataUint32                 = 3          // FWP_UINT32
	dataByteArray16            = 11         // FWP_BYTE_ARRAY16_TYPE
	dataByteBlob               = 12         // FWP_BYTE_BLOB_TYPE
	dataSecurityDescriptor     = 14         // FWP_SECURITY_DESCRIPTOR_TYPE
	dataRange                  = 0x102      // FWP_RANGE_TYPE
	matchEqual                 = 0          // FWP_MATCH_EQUAL
	matchRange                 = 5          // FWP_MATCH_RANGE

	// The sublayer is evaluated before Windows Defender Firewall's.
	sublayerWeight = 0xfff0
	// Within the sublayer the permit outweighs the block.
	permitWeight = 15
	blockWeight  = 0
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

type valueRange struct{ low, high value }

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
		unsafe.Sizeof(condition{}) != 40 || unsafe.Sizeof(session{}) != 72 || unsafe.Sizeof(sublayer{}) != 72 ||
		unsafe.Sizeof(valueRange{}) != 32 {
		panic("wfp: structure layout does not match Windows")
	}
}

// The functions return a DWORD, which arrives sign-extended in the
// register (0x8032... as 0xffffffff8032...): only the low 32 bits count.
func call(p *windows.LazyProc, args ...uintptr) error {
	r, _, _ := p.Call(args...)
	if code := uint32(r); code != 0 {
		return fmt.Errorf("%s: %w", p.Name, windows.Errno(code))
	}
	return nil
}

// Set installs the kill switch filters, replacing earlier ones in the same
// transaction, so the computer is never unprotected in between.
func Set(ks KillSwitch) error {
	if ks.Program == "" {
		return errors.New("no program")
	}
	program, err := LongPath(ks.Program)
	if err != nil {
		return fmt.Errorf("program path: %w", err)
	}
	pathW, err := windows.UTF16PtrFromString(program)
	if err != nil {
		return err
	}
	var appID *byteBlob
	if err := call(procFwpmGetAppIdFromFileName0, uintptr(unsafe.Pointer(pathW)), uintptr(unsafe.Pointer(&appID))); err != nil {
		return err
	}
	defer procFwpmFreeMemory0.Call(uintptr(unsafe.Pointer(&appID)))
	permit := []condition{{fieldKey: conditionALEAppID, matchType: matchEqual,
		value: value{typ: dataByteBlob, val: uintptr(unsafe.Pointer(appID))}}}
	var sd *windows.SECURITY_DESCRIPTOR
	var mem any
	if permitUsers != "" {
		if sd, err = windows.SecurityDescriptorFromString(permitUsers); err != nil {
			return err
		}
		// On the heap (it escapes through mem), like sd itself.
		users := &byteBlob{size: sd.Length(), data: (*byte)(unsafe.Pointer(sd))}
		mem = users
		permit = append(permit, condition{fieldKey: conditionALEUserID, matchType: matchEqual,
			value: value{typ: dataSecurityDescriptor, val: uintptr(unsafe.Pointer(users))}})
	}

	return withEngine(func(engine windows.Handle) error {
		present, haveSublayer, err := existing(engine)
		if err != nil {
			return err
		}
		return transaction(engine, func() error {
			for _, k := range present {
				if err := call(procFwpmFilterDeleteByKey0, uintptr(engine), uintptr(unsafe.Pointer(k))); err != nil {
					return err
				}
			}
			if !haveSublayer {
				name, _ := windows.UTF16PtrFromString("NOVER kill switch")
				sl := sublayer{subLayerKey: sublayerKey, displayData: displayData{name: name},
					flags: sublayerFlagPersistent, weight: sublayerWeight}
				if err := call(procFwpmSubLayerAdd0, uintptr(engine), uintptr(unsafe.Pointer(&sl)), 0); err != nil {
					return err
				}
			}
			for _, v6 := range []bool{false, true} {
				layer, pk, bk := layerALEAuthConnectV4, &permitV4Key, &blockV4Key
				if v6 {
					layer, pk, bk = layerALEAuthConnectV6, &permitV6Key, &blockV6Key
				}
				err := addFilter(engine, *pk, layer, "NOVER kill switch: allow noverd", actionPermit, permitWeight, permit)
				runtime.KeepAlive(mem)
				runtime.KeepAlive(sd)
				if err != nil {
					return err
				}
				block, blockMem := blockConditions(ks, v6)
				if len(block) == 0 {
					continue
				}
				err = addFilter(engine, *bk, layer, "NOVER kill switch", actionBlock, blockWeight, block)
				runtime.KeepAlive(blockMem)
				if err != nil {
					return err
				}
			}
			return nil
		})
	})
}

// LongPath expands 8.3 short names in an existing file's path (such as
// C:\Users\RUNNER~1\...). The permit's application ID must name the
// program the way Windows names the running image, or it never matches.
func LongPath(p string) (string, error) {
	in, err := windows.UTF16PtrFromString(p)
	if err != nil {
		return "", err
	}
	buf := make([]uint16, windows.MAX_PATH+1)
	for {
		n, err := windows.GetLongPathName(in, &buf[0], uint32(len(buf)))
		if err != nil {
			return "", err
		}
		if int(n) < len(buf) {
			return windows.UTF16ToString(buf[:n]), nil
		}
		buf = make([]uint16, n)
	}
}

// Remove deletes the kill switch filters, if there are any.
func Remove() error {
	return withEngine(func(engine windows.Handle) error {
		present, haveSublayer, err := existing(engine)
		if err != nil || (len(present) == 0 && !haveSublayer) {
			return err
		}
		return transaction(engine, func() error {
			for _, k := range present {
				if err := call(procFwpmFilterDeleteByKey0, uintptr(engine), uintptr(unsafe.Pointer(k))); err != nil {
					return err
				}
			}
			if haveSublayer {
				return call(procFwpmSubLayerDeleteByKey0, uintptr(engine), uintptr(unsafe.Pointer(&sublayerKey)))
			}
			return nil
		})
	})
}

// withEngine opens a (non-dynamic) session: what it adds outlives it.
func withEngine(fn func(windows.Handle) error) error {
	name, _ := windows.UTF16PtrFromString("NOVER")
	sess := session{displayData: displayData{name: name}}
	var engine windows.Handle
	if err := call(procFwpmEngineOpen0, 0, rpcCAuthnWinNT, 0, uintptr(unsafe.Pointer(&sess)), uintptr(unsafe.Pointer(&engine))); err != nil {
		return err
	}
	defer procFwpmEngineClose0.Call(uintptr(engine))
	return fn(engine)
}

func transaction(engine windows.Handle, fn func() error) error {
	if err := call(procFwpmTransactionBegin0, uintptr(engine), 0); err != nil {
		return err
	}
	if err := fn(); err != nil {
		procFwpmTransactionAbort0.Call(uintptr(engine))
		return err
	}
	return call(procFwpmTransactionCommit0, uintptr(engine))
}

// existing returns which of NOVER's filters and whether its sublayer are
// installed. Looked up before a transaction, so no call in it fails on
// purpose.
func existing(engine windows.Handle) ([]*windows.GUID, bool, error) {
	var present []*windows.GUID
	for _, k := range filterKeys {
		ok, err := exists(procFwpmFilterGetByKey0, engine, k, windows.FWP_E_FILTER_NOT_FOUND)
		if err != nil {
			return nil, false, err
		}
		if ok {
			present = append(present, k)
		}
	}
	ok, err := exists(procFwpmSubLayerGetByKey0, engine, &sublayerKey, windows.FWP_E_SUBLAYER_NOT_FOUND)
	return present, ok, err
}

func exists(p *windows.LazyProc, engine windows.Handle, key *windows.GUID, notFound windows.Handle) (bool, error) {
	var obj unsafe.Pointer
	r, _, _ := p.Call(uintptr(engine), uintptr(unsafe.Pointer(key)), uintptr(unsafe.Pointer(&obj)))
	switch code := uint32(r); code {
	case 0:
		procFwpmFreeMemory0.Call(uintptr(unsafe.Pointer(&obj)))
		return true, nil
	case uint32(notFound):
		return false, nil
	default:
		return false, fmt.Errorf("%s: %w", p.Name, windows.Errno(code))
	}
}

func addFilter(engine windows.Handle, key, layer windows.GUID, name string, act uint32, weight uint8, conds []condition) error {
	nameW, err := windows.UTF16PtrFromString(name)
	if err != nil {
		return err
	}
	f := filter{
		filterKey:   key,
		displayData: displayData{name: nameW},
		flags:       filterFlagPersistent,
		layerKey:    layer, subLayerKey: sublayerKey,
		weight:              value{typ: dataUint8, val: uintptr(weight)},
		numFilterConditions: uint32(len(conds)),
		filterCondition:     &conds[0],
		action:              action{typ: act},
	}
	if act == actionPermit {
		// A hard permit: lower sublayers may only block with a veto.
		f.flags |= filterFlagClearActionRight
	}
	var id uint64
	err = call(procFwpmFilterAdd0, uintptr(engine), uintptr(unsafe.Pointer(&f)), 0, uintptr(unsafe.Pointer(&id)))
	runtime.KeepAlive(&f)
	runtime.KeepAlive(conds)
	return err
}

// blockConditions returns the conditions of one family's block filter
// (none if that family has nothing to block) and the memory they point
// to, which the caller keeps alive until the filter is added. Conditions
// on the same field are ORed, different fields ANDed.
func blockConditions(ks KillSwitch, v6 bool) ([]condition, any) {
	var local, remote []Range
	for _, r := range ks.Local {
		if r.From.Is6() == v6 && r.To.Is6() == v6 {
			local = append(local, r)
		}
	}
	for _, r := range ks.Remote {
		if r.From.Is6() == v6 && r.To.Is6() == v6 {
			remote = append(remote, r)
		}
	}
	if len(local) == 0 || len(remote) == 0 {
		return nil, nil
	}
	n := len(local) + len(remote)
	// Heap memory of a fixed size, so the pointers stored in the
	// conditions as integers stay valid.
	conds := make([]condition, 0, n)
	ranges := make([]valueRange, n)
	addrs := make([][16]byte, 2*n)
	for i, r := range append(local, remote...) {
		if v6 {
			addrs[2*i], addrs[2*i+1] = r.From.As16(), r.To.As16()
			ranges[i] = valueRange{
				low:  value{typ: dataByteArray16, val: uintptr(unsafe.Pointer(&addrs[2*i]))},
				high: value{typ: dataByteArray16, val: uintptr(unsafe.Pointer(&addrs[2*i+1]))},
			}
		} else {
			// IPv4 addresses are host-order integers.
			from, to := r.From.As4(), r.To.As4()
			ranges[i] = valueRange{
				low:  value{typ: dataUint32, val: uintptr(binary.BigEndian.Uint32(from[:]))},
				high: value{typ: dataUint32, val: uintptr(binary.BigEndian.Uint32(to[:]))},
			}
		}
		field := conditionRemoteAddr
		if i < len(local) {
			field = conditionLocalAddr
		}
		conds = append(conds, condition{fieldKey: field, matchType: matchRange,
			value: value{typ: dataRange, val: uintptr(unsafe.Pointer(&ranges[i]))}})
	}
	return conds, [2]any{ranges, addrs}
}
