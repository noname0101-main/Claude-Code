package daemon

import (
	"fmt"
	"path/filepath"
	"testing"
)

func TestSplitAppsSetting(t *testing.T) {
	e := newEnv(t)
	e.call("subscribe", nil)
	e.mustCall("register", map[string]any{"email": "split@example.com", "password": "a long password"})
	if !splitSupported {
		if _, er := e.call("settings_set", map[string]any{"split_apps": []string{`C:\Games`}}); er["code"] != "unsupported" {
			t.Fatal("split tunnelling accepted on a system without it:", er)
		}
		if _, er := e.call("settings_set", map[string]any{"split_apps": []string{}}); er != nil {
			t.Fatal(er)
		}
		return
	}

	windir := splitProtected()[0]
	for in, code := range map[string]string{
		filepath.Join(windir, "System32", "svchost.exe"): "split_protected",
		windir[:3]:      "split_protected", // the whole drive
		"game.exe":      "bad_request",
		`C:\Games\a*b`:  "bad_request",
		`C:\Games\..\x`: "bad_request",
	} {
		if _, er := e.call("settings_set", map[string]any{"split_apps": []string{in}}); er["code"] != code {
			t.Errorf("%q: %v, want %s", in, er, code)
		}
	}
	var many []string
	for i := range 65 {
		many = append(many, fmt.Sprintf(`C:\Games\g%d.exe`, i))
	}
	if _, er := e.call("settings_set", map[string]any{"split_apps": many}); er["code"] != "bad_request" {
		t.Fatal("65 rules accepted:", er)
	}
	set, er := e.call("settings_set", map[string]any{"split_apps": []string{`c:\Games\`, `C:\games`, `D:/Tools/fetch.exe`}})
	if er != nil {
		t.Fatal(er)
	}
	if got := fmt.Sprint(set["split_apps"]); got != `[C:\Games D:\Tools\fetch.exe]` {
		t.Fatal("split_apps", got)
	}

	// The next connection uses them, and the state says so.
	e.mustCall("connect", map[string]any{"server_id": ""})
	sess := e.session()
	if fmt.Sprint(sess.cfg.SplitApps) != `[C:\Games D:\Tools\fetch.exe]` {
		t.Fatal("session split apps", sess.cfg.SplitApps)
	}
	sess.set(true)
	if s := e.waitState("connected"); s["split_apps"] != float64(2) {
		t.Fatal("state split_apps", s["split_apps"])
	}
	e.call("disconnect", nil)
	e.waitState("disconnected")
}

// The apps read the settings' lists as lists: a fresh service must send
// [] for them, not null (the Windows app crashed on null).
func TestSettingsListsAreNeverNull(t *testing.T) {
	e := newEnv(t)
	set := e.mustCall("settings_get", nil)
	for _, k := range []string{"custom_dns", "split_apps"} {
		if l, ok := set[k].([]any); !ok || len(l) != 0 {
			t.Errorf("%s = %#v, want []", k, set[k])
		}
	}
}
