package config

import (
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"testing"

	"github.com/noname0101-main/Claude-Code/vortex/internal/core"
)

func writeCfg(t *testing.T, content string, mode os.FileMode) string {
	t.Helper()
	p := filepath.Join(t.TempDir(), "c.toml")
	if err := os.WriteFile(p, []byte(content), mode); err != nil {
		t.Fatal(err)
	}
	if err := os.Chmod(p, mode); err != nil {
		t.Fatal(err)
	}
	return p
}

func keys(t *testing.T) (string, string) {
	k, _ := core.GeneratePrivateKey()
	return k.String(), k.PublicKey().String()
}

func TestServerConfig(t *testing.T) {
	priv, _ := keys(t)
	_, pub := keys(t)
	cfg := `
[server]
private_key = "` + priv + `"
address = ["10.77.0.1/24", "fd77::1/64"]

[[peer]]
name = "laptop"
public_key = "` + pub + `"
allowed_ips = ["10.77.0.2/32", "fd77::2"]
`
	s, err := LoadServer(writeCfg(t, cfg, 0o600))
	if err != nil {
		t.Fatal(err)
	}
	if s.Server.ListenPort != DefaultPort || s.Server.MTU != 1420 || s.Server.NAT != "masquerade" || s.Server.User != "nobody" {
		t.Fatalf("defaults not applied: %+v", s.Server)
	}
	if len(s.Peers[0].Prefixes) != 2 || s.Peers[0].Prefixes[1].String() != "fd77::2/128" {
		t.Fatalf("prefixes: %v", s.Peers[0].Prefixes)
	}
	if s.PrivateKey.IsZero() || s.Server.PrivateKey != "" {
		t.Fatal("private key handling")
	}
}

func TestRefusesLoosePermissions(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("unix permissions")
	}
	priv, _ := keys(t)
	p := writeCfg(t, "[client]\nprivate_key = \""+priv+"\"\n", 0o644)
	_, err := LoadClient(p)
	if err == nil || !strings.Contains(err.Error(), "0600") {
		t.Fatalf("expected permission error, got %v", err)
	}
	p2 := writeCfg(t, "[client]\n", 0o640)
	if _, err := LoadServer(p2); err == nil {
		t.Fatal("group-readable file accepted")
	}
}

func TestClientConfigAndErrors(t *testing.T) {
	priv, _ := keys(t)
	_, spub := keys(t)
	good := `
[client]
private_key = "` + priv + `"
address = ["10.77.0.2/32"]
dns = ["10.77.0.1"]
kill_switch = true

[server]
public_key = "` + spub + `"
endpoint = "203.0.113.1:51443"
`
	c, err := LoadClient(writeCfg(t, good, 0o600))
	if err != nil {
		t.Fatal(err)
	}
	if !c.AutoMTUEnabled() || !c.AllowLANEnabled() || c.KeepaliveDuration().Seconds() != 25 || len(c.Client.RoutePfx) != 2 {
		t.Fatalf("client defaults: %+v", c.Client)
	}
	ep, err := c.ResolveEndpoint()
	if err != nil || ep.String() != "203.0.113.1:51443" {
		t.Fatal(ep, err)
	}
	bad := map[string]string{
		"unknown key": strings.Replace(good, "kill_switch", "kilswitch", 1),
		"bad dns":     strings.Replace(good, `"10.77.0.1"`, `"nope"`, 1),
		"no endpoint": strings.Replace(good, `endpoint = "203.0.113.1:51443"`, "", 1),
		"bad key":     strings.Replace(good, spub, "AAAA", 1),
		"bad mtu":     strings.Replace(good, "kill_switch = true", "mtu = 100", 1),
	}
	for name, cfg := range bad {
		if _, err := LoadClient(writeCfg(t, cfg, 0o600)); err == nil {
			t.Errorf("%s: accepted", name)
		}
	}
}

func TestPrivateKeyFile(t *testing.T) {
	if runtime.GOOS == "windows" {
		t.Skip("unix permissions")
	}
	priv, _ := keys(t)
	_, spub := keys(t)
	dir := t.TempDir()
	kf := filepath.Join(dir, "client.key")
	os.WriteFile(kf, []byte(priv+"\n"), 0o644)
	cfg := filepath.Join(dir, "c.toml")
	os.WriteFile(cfg, []byte("[client]\nprivate_key_file = \"client.key\"\naddress=[\"10.0.0.2\"]\n[server]\npublic_key=\""+spub+"\"\nendpoint=\"h:1\"\n"), 0o600)
	if _, err := LoadClient(cfg); err == nil {
		t.Fatal("world-readable key file accepted")
	}
	os.Chmod(kf, 0o600)
	if _, err := LoadClient(cfg); err != nil {
		t.Fatal(err)
	}
}
