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
