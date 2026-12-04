//go:build windows

package main

import (
	"errors"
	"os"
	"path/filepath"

	"golang.org/x/sys/windows"
)

const defaultServerSocket = `C:\ProgramData\NOVER\server.sock`

const defaultInterface = "NOVER"

func programData() string {
	if pd := os.Getenv("ProgramData"); pd != "" {
		return pd
	}
	return `C:\ProgramData`
}

func defaultClientConfig() string { return filepath.Join(programData(), "NOVER", "client.toml") }

func defaultClientSocket() string { return filepath.Join(programData(), "NOVER", "client.sock") }

func requireAdmin() error {
	if !windows.GetCurrentProcessToken().IsElevated() {
		return errors.New("this command needs Administrator rights (run from an elevated prompt)")
	}
	return nil
}
