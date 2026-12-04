//go:build !windows

package daemon

import "os"

// On Unix the state file is root-only (0600 in a 0700 directory); secrets
// are stored as they are.
func protect(b []byte) ([]byte, error)   { return append([]byte(nil), b...), nil }
func unprotect(b []byte) ([]byte, error) { return append([]byte(nil), b...), nil }

func restrictFile(f *os.File) error { return f.Chmod(0o600) }
