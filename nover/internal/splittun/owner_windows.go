//go:build windows

package splittun

import (
	"encoding/binary"
	"errors"
	"net/netip"
	"sync"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
)

// The connection tables of iphlpapi.dll say which process owns a socket.
// Their rows are read by byte offset (layouts from iprtrmib.h/tcpmib.h/
// udpmib.h), so struct padding cannot get in the way.

var (
	modiphlpapi             = windows.NewLazySystemDLL("iphlpapi.dll")
	procGetExtendedTcpTable = modiphlpapi.NewProc("GetExtendedTcpTable")
	procGetExtendedUdpTable = modiphlpapi.NewProc("GetExtendedUdpTable")
)

const (
	tcpTableOwnerPIDAll = 5 // TCP_TABLE_OWNER_PID_ALL
	udpTableOwnerPID    = 1 // UDP_TABLE_OWNER_PID

	tcp4Row = 24 // MIB_TCPROW_OWNER_PID
	tcp6Row = 56 // MIB_TCP6ROW_OWNER_PID
	udp4Row = 12 // MIB_UDPROW_OWNER_PID
	udp6Row = 28 // MIB_UDP6ROW_OWNER_PID

	// A table younger than this answers lookups without being read again.
	// A new flow's socket exists before its first packet, so a miss means
	// the table is older than the socket and is read once more.
	tableFresh = 500 * time.Millisecond
	// How long a process ID's program path is remembered.
	pathFresh = 5 * time.Second
)

type tableKind int

const (
	tcp4Table tableKind = iota
	tcp6Table
	udp4Table
	udp6Table
	numTables
)

type table struct {
	rows  []byte // the rows, without the entry count
	taken time.Time
}

// windowsOwner finds the program behind a flow from the connection tables.
type windowsOwner struct {
	mu     sync.Mutex
	tables [numTables]table
	paths  map[uint32]pathEntry
	self   uint32
}

type pathEntry struct {
	path  string
	taken time.Time
}

// NewOwner returns the Windows process lookup.
func NewOwner() Owner {
	return &windowsOwner{paths: map[uint32]pathEntry{}, self: windows.GetCurrentProcessId()}
}

// Program returns the full path of the program that owns the socket at
// local (talking to remote), or "" if no program could be found.
func (o *windowsOwner) Program(p Proto, local, remote netip.AddrPort) (string, error) {
	o.mu.Lock()
	defer o.mu.Unlock()
	start := time.Now()
	pid, found, err := o.find(p, local, remote, start.Add(-tableFresh))
	if err == nil && !found {
		// The tables may be older than the socket: read them again
		// (those not already read during this lookup).
		pid, found, err = o.find(p, local, remote, start)
	}
	if err != nil || !found || pid == 0 || pid == 4 || pid == o.self {
		// 0 and 4 are the idle process and the kernel; NOVER itself never
		// bypasses the tunnel.
		return "", err
	}
	return o.path(pid)
}

func (o *windowsOwner) find(p Proto, local, remote netip.AddrPort, since time.Time) (uint32, bool, error) {
	if p == TCP {
		if local.Addr().Is4() {
			rows, err := o.table(tcp4Table, since)
			if err != nil {
				return 0, false, err
			}
			if pid, ok := findTCP4(rows, local, remote); ok {
				return pid, true, nil
			}
			// A dual-stack socket's IPv4 connection.
			local = netip.AddrPortFrom(netip.AddrFrom16(local.Addr().As16()), local.Port())
			remote = netip.AddrPortFrom(netip.AddrFrom16(remote.Addr().As16()), remote.Port())
		}
		rows, err := o.table(tcp6Table, since)
		if err != nil {
			return 0, false, err
		}
		pid, ok := findTCP6(rows, local, remote)
		return pid, ok, nil
	}
	if local.Addr().Is4() {
		rows, err := o.table(udp4Table, since)
		if err != nil {
			return 0, false, err
		}
		if pid, ok := findUDP(rows, udp4Row, 0, 4, 4, 8, local); ok {
			return pid, true, nil
		}
		local = netip.AddrPortFrom(netip.AddrFrom16(local.Addr().As16()), local.Port())
	}
	rows, err := o.table(udp6Table, since)
	if err != nil {
		return 0, false, err
	}
	pid, ok := findUDP(rows, udp6Row, 0, 16, 20, 24, local)
	return pid, ok, nil
}

// table returns a connection table, read again if it is older than since.
func (o *windowsOwner) table(k tableKind, since time.Time) ([]byte, error) {
	t := &o.tables[k]
	if t.rows != nil && !t.taken.Before(since) {
		return t.rows, nil
	}
	taken := time.Now()
	rows, err := readTable(k)
	if err != nil {
		return nil, err
	}
	t.rows, t.taken = rows, taken
	return rows, nil
}

func readTable(k tableKind) ([]byte, error) {
	proc, af, class, rowSize := procGetExtendedTcpTable, uint32(windows.AF_INET), uint32(tcpTableOwnerPIDAll), tcp4Row
	switch k {
	case tcp6Table:
		af, rowSize = windows.AF_INET6, tcp6Row
	case udp4Table:
		proc, class, rowSize = procGetExtendedUdpTable, udpTableOwnerPID, udp4Row
	case udp6Table:
		proc, af, class, rowSize = procGetExtendedUdpTable, windows.AF_INET6, udpTableOwnerPID, udp6Row
	}
	size := uint32(4 + 64*rowSize)
	for range 8 {
		buf := make([]byte, size)
		r, _, _ := proc.Call(uintptr(unsafe.Pointer(&buf[0])), uintptr(unsafe.Pointer(&size)), 0,
			uintptr(af), uintptr(class), 0)
		switch code := windows.Errno(uint32(r)); code { // a DWORD: the low 32 bits
		case 0:
			n := int(binary.LittleEndian.Uint32(buf[0:4]))
			if 4+n*rowSize > len(buf) {
				return nil, errors.New("connection table: bad size")
			}
			return buf[4 : 4+n*rowSize], nil
		case windows.ERROR_INSUFFICIENT_BUFFER:
			size += uint32(16 * rowSize) // the table may grow before the next call
		default:
			return nil, code
		}
	}
	return nil, errors.New("connection table keeps growing")
}

// Ports are in network byte order in the first two bytes of a DWORD.
func port(b []byte) uint16 { return uint16(b[0])<<8 | uint16(b[1]) }

func findTCP4(rows []byte, local, remote netip.AddrPort) (uint32, bool) {
	la, ra := local.Addr().As4(), remote.Addr().As4()
	for i := 0; i+tcp4Row <= len(rows); i += tcp4Row {
		r := rows[i : i+tcp4Row]
		// dwState, dwLocalAddr, dwLocalPort, dwRemoteAddr, dwRemotePort, dwOwningPid
		if port(r[8:]) == local.Port() && port(r[16:]) == remote.Port() &&
			[4]byte(r[4:8]) == la && [4]byte(r[12:16]) == ra {
			return binary.LittleEndian.Uint32(r[20:24]), true
		}
	}
	return 0, false
}

func findTCP6(rows []byte, local, remote netip.AddrPort) (uint32, bool) {
	la, ra := local.Addr().As16(), remote.Addr().As16()
	for i := 0; i+tcp6Row <= len(rows); i += tcp6Row {
		r := rows[i : i+tcp6Row]
		// ucLocalAddr[16], dwLocalScopeId, dwLocalPort, ucRemoteAddr[16],
		// dwRemoteScopeId, dwRemotePort, dwState, dwOwningPid
		if port(r[20:]) == local.Port() && port(r[44:]) == remote.Port() &&
			[16]byte(r[0:16]) == la && [16]byte(r[24:40]) == ra {
			return binary.LittleEndian.Uint32(r[52:56]), true
		}
	}
	return 0, false
}

// findUDP finds the socket bound to local's port, on local's address or on
// all addresses (a specific address wins).
func findUDP(rows []byte, rowSize, addrOff, addrLen, portOff, pidOff int, local netip.AddrPort) (uint32, bool) {
	want := local.Addr().AsSlice()
	var anyPID uint32
	anyFound := false
	for i := 0; i+rowSize <= len(rows); i += rowSize {
		r := rows[i : i+rowSize]
		if port(r[portOff:]) != local.Port() {
			continue
		}
		a := r[addrOff : addrOff+addrLen]
		pid := binary.LittleEndian.Uint32(r[pidOff:])
		if string(a) == string(want) {
			return pid, true
		}
		if isZero(a) && !anyFound {
			anyPID, anyFound = pid, true
		}
	}
	return anyPID, anyFound
}

func isZero(b []byte) bool {
	for _, c := range b {
		if c != 0 {
			return false
		}
	}
	return true
}

// path returns the program path of a process.
func (o *windowsOwner) path(pid uint32) (string, error) {
	now := time.Now()
	if e, ok := o.paths[pid]; ok && now.Sub(e.taken) < pathFresh {
		return e.path, nil
	}
	if len(o.paths) > 4096 {
		for k, e := range o.paths {
			if now.Sub(e.taken) >= pathFresh {
				delete(o.paths, k)
			}
		}
	}
	h, err := windows.OpenProcess(windows.PROCESS_QUERY_LIMITED_INFORMATION, false, pid)
	if err != nil {
		return "", err
	}
	defer windows.CloseHandle(h)
	var buf []uint16
	var n uint32
	for _, size := range []uint32{windows.MAX_PATH + 1, windows.MAX_LONG_PATH} {
		buf, n = make([]uint16, size), size
		if err = windows.QueryFullProcessImageName(h, 0, &buf[0], &n); err != windows.ERROR_INSUFFICIENT_BUFFER {
			break
		}
	}
	if err != nil {
		return "", err
	}
	p := windows.UTF16ToString(buf[:n])
	o.paths[pid] = pathEntry{path: p, taken: now}
	return p, nil
}
