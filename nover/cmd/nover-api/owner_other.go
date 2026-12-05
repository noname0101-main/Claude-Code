//go:build !unix

package main

import "os"

type owner struct{ uid, gid int }

func fileOwner(os.FileInfo) (owner, bool) { return owner{}, false }
