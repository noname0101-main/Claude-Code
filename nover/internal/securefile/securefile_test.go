package securefile

import (
	"errors"
	"io/fs"
	"os"
	"path/filepath"
	"runtime"
	"testing"
)

func TestCreate(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "secret")
	f, err := Create(path, OwnerAndSystem)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := f.Write([]byte("key material")); err != nil {
		t.Fatal(err)
	}
	if err := f.Sync(); err != nil {
		t.Fatal(err)
	}
	if err := f.Close(); err != nil {
		t.Fatal(err)
	}
	// The creator can read it back.
	if b, err := os.ReadFile(path); err != nil || string(b) != "key material" {
		t.Fatalf("read back %q %v", b, err)
	}
	if runtime.GOOS != "windows" {
		fi, err := os.Stat(path)
		if err != nil || fi.Mode().Perm() != 0o600 {
			t.Fatalf("mode %v err %v", fi.Mode().Perm(), err)
		}
	}
	checkRestricted(t, path)
	if _, err := Create(path, OwnerAndSystem); !errors.Is(err, fs.ErrExist) {
		t.Fatalf("existing file: %v", err)
	}
}

func TestCreateTempAndRename(t *testing.T) {
	dir := t.TempDir()
	f, err := CreateTemp(dir, ".state-", OwnerAndSystem)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := f.Write([]byte("{}")); err != nil {
		t.Fatal(err)
	}
	f.Close()
	final := filepath.Join(dir, "state.json")
	if err := os.Rename(f.Name(), final); err != nil {
		t.Fatal(err)
	}
	checkRestricted(t, final)
}
