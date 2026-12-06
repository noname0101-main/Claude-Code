package udp

import "golang.org/x/sys/windows"

// Not exported by x/sys/windows (ws2ipdef.h).
const (
	ipDontFragment   = 14
	ipv6DontFragment = 14
)

func setDF(fd uintptr, family int, on bool) error {
	v := 0
	if on {
		v = 1
	}
	if family == 4 {
		return windows.SetsockoptInt(windows.Handle(fd), windows.IPPROTO_IP, ipDontFragment, v)
	}
	return windows.SetsockoptInt(windows.Handle(fd), windows.IPPROTO_IPV6, ipv6DontFragment, v)
}
