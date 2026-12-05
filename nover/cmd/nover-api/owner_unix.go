//go:build unix

package main

import (
	"os"
	"syscall"
)

type owner struct{ uid, gid int }

// fileOwner returns the owner of a file.
func fileOwner(fi os.FileInfo) (owner, bool) {
	st, ok := fi.Sys().(*syscall.Stat_t)
	if !ok {
		return owner{}, false
	}
	return owner{int(st.Uid), int(st.Gid)}, true
}

// openToOthers reports whether the file's group or others may read it.
func openToOthers(fi os.FileInfo) bool { return fi.Mode().Perm()&0o077 != 0 }
