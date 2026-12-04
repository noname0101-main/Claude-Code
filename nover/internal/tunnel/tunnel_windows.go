package tunnel

import (
	"crypto/sha256"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

// Wintun is a generic layer-3 TUN driver for Windows (https://www.wintun.net).
// NOVER calls its documented C API in wintun.dll directly. The DLL is only
// loaded from the directory of the running executable (an admin-only
// install directory), never from the DLL search path.

const (
	ringCapacity = 0x800000 // 8 MiB receive and send rings
	spinFor      = 50 * time.Microsecond
	tunnelType   = "NOVER"
)

var (
	wtOnce sync.Once
	wtErr  error
	wt     struct {
		createAdapter, closeAdapter, getAdapterLUID      uintptr
		startSession, endSession, getReadWaitEvent       uintptr
		receivePacket, releaseReceivePacket              uintptr
		allocateSendPacket, sendPacket, getDriverVersion uintptr
	}
)

func loadWintun() error {
	wtOnce.Do(func() {
		exe, err := os.Executable()
		if err != nil {
			wtErr = err
			return
		}
		path := filepath.Join(filepath.Dir(exe), "wintun.dll")
		h, err := windows.LoadLibraryEx(path, 0, windows.LOAD_LIBRARY_SEARCH_SYSTEM32|windows.LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR)
		if err != nil {
			wtErr = fmt.Errorf("load %s: %w (wintun.dll must be installed next to the executable)", path, err)
			return
		}
		get := func(name string) uintptr {
			a, err := windows.GetProcAddress(h, name)
			if err != nil && wtErr == nil {
				wtErr = fmt.Errorf("wintun.dll: %s: %w", name, err)
			}
			return a
		}
		wt.createAdapter = get("WintunCreateAdapter")
		wt.closeAdapter = get("WintunCloseAdapter")
		wt.getAdapterLUID = get("WintunGetAdapterLUID")
		wt.startSession = get("WintunStartSession")
		wt.endSession = get("WintunEndSession")
		wt.getReadWaitEvent = get("WintunGetReadWaitEvent")
		wt.receivePacket = get("WintunReceivePacket")
		wt.releaseReceivePacket = get("WintunReleaseReceivePacket")
		wt.allocateSendPacket = get("WintunAllocateSendPacket")
		wt.sendPacket = get("WintunSendPacket")
		wt.getDriverVersion = get("WintunGetRunningDriverVersion")
	})
	return wtErr
}

// bytePtr converts a pointer into driver-owned ring memory (not Go memory).
func bytePtr(p uintptr) *byte { return *(**byte)(unsafe.Pointer(&p)) }

// adapterGUID is derived from the adapter name, so Windows recognises the
// same adapter (and its network profile) across restarts.
func adapterGUID(name string) windows.GUID {
	h := sha256.Sum256([]byte("NOVER Wintun adapter\x00" + name))
	g := windows.GUID{
		Data1: uint32(h[0])<<24 | uint32(h[1])<<16 | uint32(h[2])<<8 | uint32(h[3]),
		Data2: uint16(h[4])<<8 | uint16(h[5]),
		Data3: (uint16(h[6])<<8|uint16(h[7]))&0x0fff | 0x4000,
	}
	copy(g.Data4[:], h[8:16])
	g.Data4[0] = g.Data4[0]&0x3f | 0x80
	return g
}

// Device is a Wintun adapter with an open session.
type Device struct {
	adapter    uintptr
	session    uintptr
	readEvent  windows.Handle
	closeEvent windows.Handle
	name       string
	luid       uint64
	mu         sync.RWMutex // held for reading during I/O; Close takes it for writing
	closed     atomic.Bool
}

// Create creates the Wintun adapter name. The MTU is applied by netcfg.
func Create(name string, mtu int) (*Device, error) {
	if err := loadWintun(); err != nil {
		return nil, err
	}
	name16, err := windows.UTF16PtrFromString(name)
	if err != nil {
		return nil, err
	}
	type16, _ := windows.UTF16PtrFromString(tunnelType)
	guid := adapterGUID(name)
	a, _, e := syscall.SyscallN(wt.createAdapter,
		uintptr(unsafe.Pointer(name16)), uintptr(unsafe.Pointer(type16)), uintptr(unsafe.Pointer(&guid)))
	if a == 0 {
		return nil, fmt.Errorf("create Wintun adapter %q: %w", name, e)
	}
	d := &Device{adapter: a, name: name}
	syscall.SyscallN(wt.getAdapterLUID, a, uintptr(unsafe.Pointer(&d.luid)))
	s, _, e := syscall.SyscallN(wt.startSession, a, ringCapacity)
	if s == 0 {
		syscall.SyscallN(wt.closeAdapter, a)
		return nil, fmt.Errorf("start Wintun session: %w", e)
	}
	d.session = s
	ev, _, _ := syscall.SyscallN(wt.getReadWaitEvent, s)
	d.readEvent = windows.Handle(ev)
	d.closeEvent, err = windows.CreateEvent(nil, 1, 0, nil)
	if err != nil {
		syscall.SyscallN(wt.endSession, s)
		syscall.SyscallN(wt.closeAdapter, a)
		return nil, err
	}
	runtime.KeepAlive(name16)
	runtime.KeepAlive(type16)
	return d, nil
}

// Name returns the adapter name.
func (d *Device) Name() string { return d.name }

// LUID returns the adapter's locally unique identifier.
func (d *Device) LUID() uint64 { return d.luid }

// BatchSize is the maximum number of packets one Read returns.
func (d *Device) BatchSize() int { return 32 }

// Read returns the packets waiting in the receive ring (at least one),
// blocking until one arrives.
func (d *Device) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	d.mu.RLock()
	defer d.mu.RUnlock()
	var spinStart time.Time
	for {
		if d.closed.Load() {
			return 0, ErrClosed
		}
		n := 0
		for n < len(bufs) {
			var size uint32
			p, _, e := syscall.SyscallN(wt.receivePacket, d.session, uintptr(unsafe.Pointer(&size)))
			if p == 0 {
				switch e {
				case windows.ERROR_NO_MORE_ITEMS:
				case windows.ERROR_HANDLE_EOF:
					return n, ErrClosed
				case windows.ERROR_INVALID_DATA:
					return n, errors.New("wintun: receive ring corrupt")
				default:
					return n, fmt.Errorf("wintun receive: %w", e)
				}
				break
			}
			if int(size) <= len(bufs[n])-offset {
				sizes[n] = copy(bufs[n][offset:], unsafe.Slice(bytePtr(p), size))
				n++
			}
			syscall.SyscallN(wt.releaseReceivePacket, d.session, p)
		}
		if n > 0 {
			return n, nil
		}
		// Spin briefly: under load the next packet is usually microseconds away
		// and waiting on the event costs a context switch.
		if spinStart.IsZero() {
			spinStart = time.Now()
		}
		if time.Since(spinStart) < spinFor {
			runtime.Gosched()
			continue
		}
		ev, err := windows.WaitForMultipleObjects([]windows.Handle{d.readEvent, d.closeEvent}, false, windows.INFINITE)
		if err != nil {
			return 0, fmt.Errorf("wintun wait: %w", err)
		}
		if ev == windows.WAIT_OBJECT_0+1 {
			return 0, ErrClosed
		}
		spinStart = time.Time{}
	}
}

// Write queues each bufs[i][offset:] on the send ring. Packets that do not
// fit because the ring is full are dropped.
func (d *Device) Write(bufs [][]byte, offset int) (int, error) {
	d.mu.RLock()
	defer d.mu.RUnlock()
	if d.closed.Load() {
		return 0, ErrClosed
	}
	var first error
	written := 0
	for _, b := range bufs {
		pkt := b[offset:]
		if len(pkt) == 0 {
			continue
		}
		p, _, e := syscall.SyscallN(wt.allocateSendPacket, d.session, uintptr(len(pkt)))
		if p == 0 {
			if e == windows.ERROR_HANDLE_EOF {
				return written, ErrClosed
			}
			if first == nil {
				first = fmt.Errorf("wintun send: %w", e)
			}
			continue
		}
		copy(unsafe.Slice(bytePtr(p), len(pkt)), pkt)
		syscall.SyscallN(wt.sendPacket, d.session, p)
		written++
	}
	return written, first
}

// Close ends the session and removes the adapter.
func (d *Device) Close() error {
	if !d.closed.CompareAndSwap(false, true) {
		return nil
	}
	windows.SetEvent(d.closeEvent)
	d.mu.Lock()
	defer d.mu.Unlock()
	syscall.SyscallN(wt.endSession, d.session)
	syscall.SyscallN(wt.closeAdapter, d.adapter)
	return windows.CloseHandle(d.closeEvent)
}
