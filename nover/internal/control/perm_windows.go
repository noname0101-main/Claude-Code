//go:build windows

package control

import (
	"net"
	"os"

	"golang.org/x/sys/windows"
)

// secureDir creates dir and restricts it (and everything created in it) to
// SYSTEM and Administrators.
func secureDir(dir string) error {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	sd, err := windows.SecurityDescriptorFromString("D:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)")
	if err != nil {
		return err
	}
	dacl, _, err := sd.DACL()
	if err != nil {
		return err
	}
	return windows.SetNamedSecurityInfo(dir, windows.SE_FILE_OBJECT,
		windows.DACL_SECURITY_INFORMATION|windows.PROTECTED_DACL_SECURITY_INFORMATION, nil, nil, dacl, nil)
}

func listenRestricted(path string) (net.Listener, error) {
	return net.Listen("unix", path)
}
