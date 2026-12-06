//go:build windows && (amd64 || arm64)

package wfp_test

import (
	"context"
	"net/netip"
	"os"
	"os/exec"
	"strings"
	"testing"
	"time"

	"golang.org/x/sys/windows"

	"github.com/noname0101-main/Claude-Code/nover/internal/netcfg"
	"github.com/noname0101-main/Claude-Code/nover/internal/splittun"
	"github.com/noname0101-main/Claude-Code/nover/internal/wfp"
)

func powershell(t *testing.T, script string) string {
	t.Helper()
	out, err := exec.Command("powershell", "-NoProfile", "-NonInteractive", "-Command", script).CombinedOutput()
	if err != nil {
		t.Fatalf("powershell %q: %v\n%s", script, err, out)
	}
	return strings.TrimSpace(string(out))
}

// TestPermitProgramOverridesFirewallBlock is the split tunnel's situation
// with the kill switch on: a Windows Defender Firewall rule blocks a
// destination, and a socket bound to the physical interface (as for a
// program that bypasses the tunnel) must still reach it while the permit
// is open, and only then.
func TestPermitProgramOverridesFirewallBlock(t *testing.T) {
	if !windows.GetCurrentProcessToken().IsElevated() {
		t.Skip("needs administrator rights")
	}
	d := splittun.NewDialer(func(v6 bool) (uint32, error) { return netcfg.PhysicalInterface(v6, 0) })
	dial := func(dst netip.AddrPort) error {
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		c, err := d.DialTCP(ctx, dst)
		if err == nil {
			c.Close()
		}
		return err
	}
	var target netip.AddrPort
	for _, s := range []string{"1.1.1.1:443", "8.8.8.8:443", "9.9.9.9:443"} {
		if dial(netip.MustParseAddrPort(s)) == nil {
			target = netip.MustParseAddrPort(s)
			break
		}
	}
	if !target.IsValid() {
		t.Skip("no internet connection")
	}

	// Firewall rules only apply on profiles where the firewall is on.
	disabled := powershell(t, "(Get-NetFirewallProfile | Where-Object { -not $_.Enabled } | ForEach-Object { $_.Name }) -join ','")
	if disabled != "" {
		powershell(t, "Set-NetFirewallProfile -Profile "+disabled+" -Enabled True")
		t.Cleanup(func() { powershell(t, "Set-NetFirewallProfile -Profile "+disabled+" -Enabled False") })
	}
	powershell(t, "New-NetFirewallRule -Name 'NOVER-TEST-WFP' -DisplayName 'NOVER test (wfp)' -Direction Outbound -Action Block -Protocol Any -RemoteAddress "+
		target.Addr().String()+" -Profile Any | Out-Null")
	t.Cleanup(func() { powershell(t, "Remove-NetFirewallRule -Name 'NOVER-TEST-WFP' -ErrorAction SilentlyContinue") })

	if dial(target) == nil {
		t.Fatal("the firewall rule did not block the connection")
	}
	exe, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	p, err := wfp.PermitProgram(exe, "NOVER test permit")
	if err != nil {
		t.Fatal(err)
	}
	if err := dial(target); err != nil {
		p.Close()
		t.Fatal("blocked despite the permit:", err)
	}
	if err := p.Close(); err != nil {
		t.Fatal(err)
	}
	if dial(target) == nil {
		t.Fatal("the permit outlived Close")
	}
}

func TestPermitProgramRejectsMissingProgram(t *testing.T) {
	if !windows.GetCurrentProcessToken().IsElevated() {
		t.Skip("needs administrator rights")
	}
	if _, err := wfp.PermitProgram("", "x"); err == nil {
		t.Fatal("no error for an empty path")
	}
}
