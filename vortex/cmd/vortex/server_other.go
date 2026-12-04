//go:build !linux

package main

import (
	"errors"
	"log/slog"
)

const workerCmd = "__server-worker"

var errServerLinuxOnly = errors.New("the Vortex server runs on Linux only")

func cmdServer([]string) error         { return errServerLinuxOnly }
func cmdServerWorker([]string) error   { return errServerLinuxOnly }
func cleanupServer(*slog.Logger) error { return errServerLinuxOnly }
