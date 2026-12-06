// Package tunnel implements layer-3 TUN devices for the NOVER engine
// (core.TUN): Linux /dev/net/tun with TCP segmentation offload, macOS utun,
// Windows Wintun (a generic layer-3 TUN driver, loaded from wintun.dll next
// to the executable), and file descriptors handed over by Android's
// VpnService.
//
// Write may be called from several goroutines at once. Read must only be
// called from one goroutine at a time.
package tunnel

import (
	"fmt"
	"os"
)

// ErrClosed is returned by Read and Write after Close. It matches
// os.ErrClosed with errors.Is.
var ErrClosed = fmt.Errorf("tunnel: device closed: %w", os.ErrClosed)
