package control

import (
	"os"
	"path/filepath"
	"runtime"
	"testing"
	"time"

	"github.com/noname0101-main/Claude-Code/vortex/internal/core"
)

func TestControlRoundTrip(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "run")
	path := filepath.Join(dir, "vortex.sock")
	ln, err := Listen(path)
	if err != nil {
		t.Fatal(err)
	}
	if runtime.GOOS != "windows" {
		fi, err := os.Stat(path)
		if err != nil {
			t.Fatal(err)
		}
		if fi.Mode().Perm() != 0o600 {
			t.Fatalf("socket mode %v", fi.Mode().Perm())
		}
	}
	down := make(chan struct{})
	srv := Serve(ln, Handler{
		Interface: "vx0",
		Started:   time.Now(),
		Status:    func() core.Status { return core.Status{Role: "client", MTU: 1420} },
		Down:      func() { close(down) },
	}, nil)
	// A second instance must refuse to steal the socket.
	if _, err := Listen(path); err == nil {
		t.Fatal("second listener accepted")
	}
	r, err := Call(path, "status")
	if err != nil {
		t.Fatal(err)
	}
	if r.Interface != "vx0" || r.Status == nil || r.Status.MTU != 1420 {
		t.Fatalf("bad response %+v", r)
	}
	if _, err := Call(path, "bogus"); err == nil {
		t.Fatal("unknown command accepted")
	}
	if _, err := Call(path, "down"); err != nil {
		t.Fatal(err)
	}
	select {
	case <-down:
	case <-time.After(2 * time.Second):
		t.Fatal("down not delivered")
	}
	srv.Close()
	if _, err := os.Stat(path); !os.IsNotExist(err) {
		t.Fatal("socket not removed on close")
	}
}
