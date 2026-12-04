//go:build !windows

package netcfg

import "os/exec"

func hideWindow(*exec.Cmd) {}
