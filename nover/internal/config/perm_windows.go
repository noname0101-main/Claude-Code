package config

import (
	"fmt"
	"os"

	"golang.org/x/sys/windows"
)

// CheckPermissions refuses files whose ACL grants access to broad groups
// (Everyone, Users, Authenticated Users, Guests).
func CheckPermissions(path string) error {
	fi, err := os.Stat(path)
	if err != nil {
		return err
	}
	if !fi.Mode().IsRegular() {
		return fmt.Errorf("%s: not a regular file", path)
	}
	sd, err := windows.GetNamedSecurityInfo(path, windows.SE_FILE_OBJECT, windows.DACL_SECURITY_INFORMATION)
	if err != nil {
		return fmt.Errorf("%s: read ACL: %w", path, err)
	}
	dacl, _, err := sd.DACL()
	if err != nil {
		return fmt.Errorf("%s: read DACL: %w", path, err)
	}
	if dacl == nil {
		return fmt.Errorf("%s has no DACL (everyone has access); restrict it to your user and Administrators", path)
	}
	broad := []windows.WELL_KNOWN_SID_TYPE{windows.WinWorldSid, windows.WinBuiltinUsersSid,
		windows.WinAuthenticatedUserSid, windows.WinBuiltinGuestsSid}
	for i := uint32(0); i < uint32(dacl.AceCount); i++ {
		var ace *windows.ACCESS_ALLOWED_ACE
		if err := windows.GetAce(dacl, i, &ace); err != nil {
			return fmt.Errorf("%s: read ACE: %w", path, err)
		}
		if ace.Header.AceType != windows.ACCESS_ALLOWED_ACE_TYPE {
			continue
		}
		sid := (*windows.SID)(unsafePointer(&ace.SidStart))
		for _, t := range broad {
			if sid.IsWellKnown(t) {
				return fmt.Errorf("%s is readable by a broad group; restrict it: icacls \"%s\" /inheritance:r /grant:r \"%%USERNAME%%:F\" /grant:r Administrators:F /grant:r SYSTEM:F", path, path)
			}
		}
	}
	return nil
}
