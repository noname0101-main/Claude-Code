//go:build !windows || !(amd64 || arm64)

package wfp

import "errors"

// Set is only available on 64-bit Windows.
func Set(KillSwitch) error {
	return errors.New("the Windows Filtering Platform is only used on 64-bit Windows")
}

// Remove does nothing: there are no filters to remove.
func Remove() error { return nil }
