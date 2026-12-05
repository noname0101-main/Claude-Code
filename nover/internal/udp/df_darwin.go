package udp

import "golang.org/x/sys/unix"

func setDF(fd uintptr, family int, on bool) error {
	v := 0
	if on {
		v = 1
	}
	if family == 4 {
		return unix.SetsockoptInt(int(fd), unix.IPPROTO_IP, unix.IP_DONTFRAG, v)
	}
	return unix.SetsockoptInt(int(fd), unix.IPPROTO_IPV6, unix.IPV6_DONTFRAG, v)
}
