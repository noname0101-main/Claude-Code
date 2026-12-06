//go:build windows && (amd64 || arm64)

package wfp_test

import (
	"context"
	"net"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"

	"golang.org/x/sys/windows"

	"github.com/noname0101-main/Claude-Code/nover/internal/netcfg"
	"github.com/noname0101-main/Claude-Code/nover/internal/splittun"
	"github.com/noname0101-main/Claude-Code/nover/internal/wfp"
)

func dialWith(d func(context.Context, netip.AddrPort) (net.Conn, error), dst netip.AddrPort) error {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	c, err := d(ctx, dst)
	if err == nil {
		c.Close()
	}
	return err
}

// TestKillSwitchExemptsProgram is the split tunnel's situation with the
// kill switch on: connections from the computer's own address are blocked
// for every program except noverd (here the test binary), including its
// sockets bound to the physical interface, and only while the filters are
// installed. Only the test destination is blocked, so the runner keeps
// its connection.
func TestKillSwitchExemptsProgram(t *testing.T) {
	if !windows.GetCurrentProcessToken().IsElevated() {
		t.Skip("needs administrator rights")
	}
	sys, err := windows.GetSystemDirectory()
	if err != nil {
		t.Fatal(err)
	}
	curl := filepath.Join(sys, "curl.exe")
	if _, err := os.Stat(curl); err != nil {
		t.Skip("no curl.exe:", err)
	}
	// Another program's connection, made by curl.
	other := func(dst netip.AddrPort) error {
		return exec.Command(curl, "-sk", "-o", "NUL", "--connect-timeout", "5", "https://"+dst.String()+"/").Run()
	}
	var plain net.Dialer
	own := func(ctx context.Context, dst netip.AddrPort) (net.Conn, error) {
		return plain.DialContext(ctx, "tcp4", dst.String())
	}
	bound := splittun.NewDialer(func(v6 bool) (uint32, error) { return netcfg.PhysicalInterface(v6, 0) }).DialTCP

	var target netip.AddrPort
	for _, s := range []string{"1.1.1.1:443", "8.8.8.8:443", "9.9.9.9:443"} {
		ap := netip.MustParseAddrPort(s)
		if dialWith(own, ap) == nil && other(ap) == nil {
			target = ap
			break
		}
	}
	if !target.IsValid() {
		t.Skip("no internet connection")
	}
	t.Cleanup(func() {
		if err := wfp.Remove(); err != nil {
			t.Error(err)
		}
	})
	if err := wfp.Remove(); err != nil {
		t.Fatal("remove with nothing installed:", err)
	}

	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	r := func(from, to string) wfp.Range {
		return wfp.Range{From: netip.MustParseAddr(from), To: netip.MustParseAddr(to)}
	}
	ks := wfp.KillSwitch{
		Program: exe,
		// Every local address but loopback.
		Local: []wfp.Range{r("0.0.0.0", "126.255.255.255"), r("128.0.0.0", "255.255.255.255"),
			r("::", "::"), r("::2", "ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff")},
		// The IPv6 range is a documentation address: the IPv6 filter is
		// installed but blocks nothing real.
		Remote: []wfp.Range{{From: target.Addr(), To: target.Addr()}, r("2001:db8::1", "2001:db8::1")},
	}
	for round := range 2 { // the second Set replaces the first
		if err := wfp.Set(ks); err != nil {
			t.Fatal(err)
		}
		if other(target) == nil {
			t.Fatalf("round %d: another program got through the kill switch", round)
		}
		if err := dialWith(own, target); err != nil {
			// Which of the permit's conditions failed to match?
			long, lerr := wfp.LongPath(exe)
			t.Logf("program %s (long form %s, %v)", exe, long, lerr)
			restore := wfp.WithoutUserCondition()
			if serr := wfp.Set(ks); serr != nil {
				t.Log("set without the user condition:", serr)
			} else {
				t.Log("without the user condition:", dialWith(own, target))
			}
			restore()
			t.Fatalf("round %d: the exempt program was blocked: %v", round, err)
		}
		if err := dialWith(bound, target); err != nil {
			t.Fatalf("round %d: the exempt program's socket on the physical interface was blocked: %v", round, err)
		}
	}
	if err := wfp.Remove(); err != nil {
		t.Fatal(err)
	}
	if err := other(target); err != nil {
		t.Fatal("still blocked after Remove:", err)
	}
	if err := wfp.Remove(); err != nil {
		t.Fatal("second remove:", err)
	}
}

func TestSetRejectsMissingProgram(t *testing.T) {
	if err := wfp.Set(wfp.KillSwitch{}); err == nil {
		t.Fatal("no error without a program")
	}
}
