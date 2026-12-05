//go:build !unix

package main

import "os"

type owner struct{ uid, gid int }

func fileOwner(os.FileInfo) (owner, bool) { return owner{}, false }

// openToOthers cannot tell on Windows: Go reports every writable file as
// 0666 there, and who may read it is in its ACL. writePrivate gives the
// files it writes an owner-only DACL.
func openToOthers(os.FileInfo) bool { return false }
