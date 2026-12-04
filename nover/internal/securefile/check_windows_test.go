//go:build windows

package securefile

import (
	"strings"
	"testing"

	"golang.org/x/sys/windows"
)

// checkRestricted requires a protected DACL with no grant to Everyone,
// Users, Authenticated Users or Guests.
func checkRestricted(t *testing.T, path string) {
	t.Helper()
	sd, err := windows.GetNamedSecurityInfo(path, windows.SE_FILE_OBJECT, windows.DACL_SECURITY_INFORMATION)
	if err != nil {
		t.Fatal(err)
	}
	ctl, _, err := sd.Control()
	if err != nil {
		t.Fatal(err)
	}
	if ctl&windows.SE_DACL_PROTECTED == 0 {
		t.Fatalf("%s: DACL inherits from the folder", path)
	}
	s := sd.String()
	for _, broad := range []string{";;;WD)", ";;;BU)", ";;;AU)", ";;;BG)"} {
		if strings.Contains(s, broad) {
			t.Fatalf("%s: broad access in %s", path, s)
		}
	}
}
