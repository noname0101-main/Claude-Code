//go:build windows

package main

import (
	"errors"
	"os"
	"path/filepath"

	"golang.org/x/sys/windows"
)

const defaultServerSocket = `C:\ProgramData\Vortex\server.sock`

const defaultInterface = "Vortex"

func programData() string {
	if pd := os.Getenv("ProgramData"); pd != "" {
		return pd
	}
	return `C:\ProgramData`
}

func defaultClientConfig() string { return filepath.Join(programData(), "Vortex", "client.toml") }

func defaultClientSocket() string { return filepath.Join(programData(), "Vortex", "client.sock") }

func requireAdmin() error {
	if !windows.GetCurrentProcessToken().IsElevated() {
		return errors.New("this command needs Administrator rights (run from an elevated prompt)")
	}
	return nil
}

// restrictFile gives a new secret file a protected DACL: SYSTEM,
// Administrators and the file's owner only.
func restrictFile(f *os.File) error {
	sd, err := windows.SecurityDescriptorFromString("D:P(A;;FA;;;SY)(A;;FA;;;BA)(A;;FA;;;OW)")
	if err != nil {
		return err
	}
	dacl, _, err := sd.DACL()
	if err != nil {
		return err
	}
	return windows.SetSecurityInfo(windows.Handle(f.Fd()), windows.SE_FILE_OBJECT,
		windows.DACL_SECURITY_INFORMATION|windows.PROTECTED_DACL_SECURITY_INFORMATION, nil, nil, dacl, nil)
}
