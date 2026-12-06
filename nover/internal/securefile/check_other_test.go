//go:build !windows

package securefile

import "testing"

func checkRestricted(t *testing.T, path string) { t.Helper() }
