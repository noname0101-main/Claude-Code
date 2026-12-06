package daemon

import (
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/securefile"
)

// Settings are the user-visible service settings (see docs/IPC.md).
type Settings struct {
	AutoConnect  bool     `json:"auto_connect"`
	KillSwitch   bool     `json:"kill_switch"`
	AllowLAN     bool     `json:"allow_lan"`
	DNS          string   `json:"dns"` // "nover" or "custom"
	CustomDNS    []string `json:"custom_dns"`
	LastServerID *string  `json:"last_server_id"`
	APIBase      string   `json:"api_base"`
	// SplitApps are programs (full paths) and folders whose programs
	// bypass the tunnel (Windows only).
	SplitApps []string `json:"split_apps"`
}

// MarshalJSON writes empty lists as [] rather than null: the apps read
// these fields as lists.
func (s Settings) MarshalJSON() ([]byte, error) {
	type plain Settings
	p := plain(s)
	if p.CustomDNS == nil {
		p.CustomDNS = []string{}
	}
	if p.SplitApps == nil {
		p.SplitApps = []string{}
	}
	return json.Marshal(p)
}

// persisted is what noverd keeps on disk. Secret fields are sealed with
// the platform's protection (DPAPI on Windows; on Linux the file itself is
// root-only, mode 0600).
type persisted struct {
	Version     int                     `json:"version"`
	Settings    Settings                `json:"settings"`
	Email       string                  `json:"email,omitempty"`
	SessionSeal string                  `json:"session,omitempty"` // sealed session token
	DeviceID    string                  `json:"device_id,omitempty"`
	KeySeal     string                  `json:"device_key,omitempty"` // sealed private key
	Configs     map[string]TunnelConfig `json:"configs,omitempty"`    // last config per server
	Servers     []Server                `json:"servers,omitempty"`    // last server list
	ServersAt   time.Time               `json:"servers_at,omitzero"`
	// KillSwitchHeld records that the kill switch must stay engaged
	// (unexpected drop) until the user disconnects, across restarts.
	KillSwitchHeld bool `json:"kill_switch_held,omitempty"`
}

type stateFile struct {
	path string
}

func (f stateFile) load() (*persisted, error) {
	data, err := os.ReadFile(f.path)
	if errors.Is(err, os.ErrNotExist) {
		return &persisted{Version: 1}, nil
	}
	if err != nil {
		return nil, err
	}
	var p persisted
	if err := json.Unmarshal(data, &p); err != nil {
		return nil, fmt.Errorf("state file %s is corrupt: %w", f.path, err)
	}
	return &p, nil
}

// save writes the state atomically with owner-only permissions.
func (f stateFile) save(p *persisted) error {
	data, err := json.MarshalIndent(p, "", "  ")
	if err != nil {
		return err
	}
	dir := filepath.Dir(f.path)
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	tmp, err := securefile.CreateTemp(dir, ".state-", securefile.SystemOnly)
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name())
	if _, err := tmp.Write(data); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Sync(); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmp.Name(), f.path)
}

func sealString(b []byte) (string, error) {
	if len(b) == 0 {
		return "", nil
	}
	s, err := protect(b)
	if err != nil {
		return "", err
	}
	return base64.StdEncoding.EncodeToString(s), nil
}

func unsealString(s string) ([]byte, error) {
	if s == "" {
		return nil, nil
	}
	b, err := base64.StdEncoding.DecodeString(s)
	if err != nil {
		return nil, err
	}
	return unprotect(b)
}
