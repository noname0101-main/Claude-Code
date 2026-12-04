//go:build !windows

package daemon

// On Unix the state file is root-only (0600 in a 0700 directory); secrets
// are stored as they are.
func protect(b []byte) ([]byte, error)   { return append([]byte(nil), b...), nil }
func unprotect(b []byte) ([]byte, error) { return append([]byte(nil), b...), nil }
