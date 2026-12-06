//go:build !windows || !(amd64 || arm64)

package wfp

import "errors"

// Permit keeps the filters in place until Close.
type Permit struct{}

// Close removes the filters.
func (*Permit) Close() error { return nil }

// PermitProgram is only available on 64-bit Windows.
func PermitProgram(path, name string) (*Permit, error) {
	return nil, errors.New("the Windows Filtering Platform is only used on 64-bit Windows")
}
