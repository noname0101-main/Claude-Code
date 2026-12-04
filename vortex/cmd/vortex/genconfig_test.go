package main

import (
	"os"
	"path/filepath"
	"runtime"
	"testing"

	"github.com/noname0101-main/Claude-Code/vortex/internal/config"
)

// TestGenconfigOutputLoads checks that generated configs pass validation,
// are 0600, and pair up (keys crossed, distinct addresses).
func TestGenconfigOutputLoads(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "out")
	if err := cmdGenconfig([]string{"-endpoint", "vpn.example.com", "-clients", "a,b", "-out", dir}); err != nil {
		t.Fatal(err)
	}
	srv, err := config.LoadServer(filepath.Join(dir, "server.toml"))
	if err != nil {
		t.Fatal(err)
	}
	if len(srv.Peers) != 2 {
		t.Fatalf("%d peers", len(srv.Peers))
	}
	for i, name := range []string{"a", "b"} {
		path := filepath.Join(dir, name+".toml")
		if runtime.GOOS != "windows" {
			fi, err := os.Stat(path)
			if err != nil || fi.Mode().Perm() != 0o600 {
				t.Fatalf("%s: mode %v err %v", name, fi.Mode().Perm(), err)
			}
		}
		cl, err := config.LoadClient(path)
		if err != nil {
			t.Fatal(err)
		}
		if cl.Server.Key != srv.PrivateKey.PublicKey() {
			t.Fatalf("%s: wrong server key", name)
		}
		if cl.PrivateKey.PublicKey() != srv.Peers[i].Key {
			t.Fatalf("%s: key not registered on the server", name)
		}
		if cl.Client.Addresses[0].Addr() != srv.Peers[i].Prefixes[0].Addr() {
			t.Fatalf("%s: address mismatch", name)
		}
		if cl.Server.Endpoint != "vpn.example.com:51443" {
			t.Fatalf("endpoint %q", cl.Server.Endpoint)
		}
	}
	// Never overwrite existing files.
	if err := cmdGenconfig([]string{"-endpoint", "x", "-out", dir}); err == nil {
		t.Fatal("overwrote existing configs")
	}
}
