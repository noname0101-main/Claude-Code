// Package securefile creates files for secrets with their final access
// rights from the first moment: mode 0600 on Unix, and on Windows a
// protected DACL given at creation. Setting the DACL afterwards would need
// WRITE_DAC on the handle, which os.OpenFile does not request.
package securefile

import (
	"crypto/rand"
	"encoding/hex"
	"errors"
	"io/fs"
	"os"
	"path/filepath"
)

// Windows DACLs for Create. Unix ignores them and uses 0600.
const (
	// SystemOnly: SYSTEM and Administrators (state of a LocalSystem service).
	SystemOnly = "D:P(A;;FA;;;SY)(A;;FA;;;BA)"
	// OwnerAndSystem: the file's owner, SYSTEM and Administrators.
	OwnerAndSystem = "D:P(A;;FA;;;SY)(A;;FA;;;BA)(A;;FA;;;OW)"
)

// Create creates path for reading and writing. It fails if path exists.
func Create(path, windowsDACL string) (*os.File, error) {
	return create(path, windowsDACL)
}

// CreateTemp creates a new file in dir whose name starts with prefix, like
// os.CreateTemp, with the access rights of Create.
func CreateTemp(dir, prefix, windowsDACL string) (*os.File, error) {
	var b [8]byte
	for range 10 {
		if _, err := rand.Read(b[:]); err != nil {
			return nil, err
		}
		f, err := create(filepath.Join(dir, prefix+hex.EncodeToString(b[:])), windowsDACL)
		if errors.Is(err, fs.ErrExist) {
			continue
		}
		return f, err
	}
	return nil, &fs.PathError{Op: "createtemp", Path: filepath.Join(dir, prefix+"*"), Err: fs.ErrExist}
}
