package main

import (
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func TestGroup(t *testing.T) {
	for _, c := range []struct {
		n    int64
		want string
	}{
		{0, "0"}, {7, "7"}, {999, "999"}, {1000, "1,000"}, {12345, "12,345"},
		{1234567, "1,234,567"}, {-1234, "-1,234"}, {-999, "-999"},
	} {
		if got := group(c.n); got != c.want {
			t.Errorf("group(%d) = %q, want %q", c.n, got, c.want)
		}
	}
}

// TestBenchDownload reads from a server that never ends the body: the time
// limit is the normal end, so the result is a speed and no error.
func TestBenchDownload(t *testing.T) {
	chunk := make([]byte, 64<<10)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		for r.Context().Err() == nil {
			if _, err := w.Write(chunk); err != nil {
				return
			}
		}
	}))
	defer srv.Close()
	mbps, n, err := benchDownload(srv.URL, 2, 300*time.Millisecond)
	if err != nil {
		t.Fatal(err)
	}
	if mbps <= 0 || n <= 0 {
		t.Fatalf("got %.1f Mbit/s, %d bytes", mbps, n)
	}
}

func TestBenchDownloadErrors(t *testing.T) {
	srv := httptest.NewServer(http.NotFoundHandler())
	defer srv.Close()
	if _, n, err := benchDownload(srv.URL, 2, time.Second); err == nil || n != 0 {
		t.Fatalf("404: got n=%d err=%v, want an error", n, err)
	}
	if _, _, err := benchDownload("ftp://example.invalid/x", 1, time.Second); err == nil {
		t.Fatal("ftp URL accepted")
	}
}
