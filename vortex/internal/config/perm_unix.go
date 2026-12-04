//go:build !windows

package config

import (
	"fmt"
	"os"
)

// CheckPermissions refuses files that group or others can access.
func CheckPermissions(path string) error {
	fi, err := os.Stat(path)
	if err != nil {
		return err
	}
	if !fi.Mode().IsRegular() {
		return fmt.Errorf("%s: not a regular file", path)
	}
	if perm := fi.Mode().Perm(); perm&0o077 != 0 {
		return fmt.Errorf("%s has permissions %04o; files containing keys must be 0600 (run: chmod 600 %s)", path, perm, path)
	}
	return nil
}
