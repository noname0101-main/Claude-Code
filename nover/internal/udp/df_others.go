//go:build !linux && !darwin && !windows

package udp

import "errors"

func setDF(fd uintptr, family int, on bool) error { return errors.New("udp: DF not supported") }
