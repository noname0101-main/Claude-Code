package splittun

import (
	"errors"
	"strings"
	"testing"
)

func TestRulesMatch(t *testing.T) {
	r := NewRules([]string{`C:\Games`, `D:\Tools\fetch.exe`, `\\nas\share\apps`, `..\bad`})
	if r.Len() != 3 {
		t.Fatalf("Len = %d, want 3 (a rule with .. is dropped)", r.Len())
	}
	for prog, want := range map[string]bool{
		`C:\Games\Steam\steam.exe`:        true,
		`c:\games\game.exe`:               true,
		`C:/Games/x/y/z.exe`:              true,
		`C:\Games`:                        true,
		`C:\GamesExtra\cheat.exe`:         false, // a prefix, not inside the folder
		`C:\Games\..\Windows\x.exe`:       false, // .. never matches
		`D:\Tools\fetch.exe`:              true,
		`D:\TOOLS\FETCH.EXE`:              true,
		`D:\Tools\fetch.exe.bak`:          false,
		`D:\Tools\other.exe`:              false,
		`\\NAS\Share\Apps\tool.exe`:       true,
		`\\nas\share\other\tool.exe`:      false,
		`nas\share\apps\tool.exe`:         false, // not the share
		``:                                false,
		`C:\Windows\System32\svchost.exe`: false,
	} {
		if got := r.Match(prog); got != want {
			t.Errorf("Match(%q) = %v, want %v", prog, got, want)
		}
	}
	if (Rules{}).Match(`C:\Games\game.exe`) {
		t.Error("empty rules matched")
	}
}

func TestCleanPath(t *testing.T) {
	protected := []string{`C:\Windows`, `C:\Program Files\NOVER`}
	ok := map[string]string{
		`c:\Games\Steam\steam.exe`:        `C:\Games\Steam\steam.exe`,
		`C:/Games//Steam/./`:              `C:\Games\Steam`,
		`  D:\Tools\fetch.exe  `:          `D:\Tools\fetch.exe`,
		`\\nas\share\apps`:                `\\nas\share\apps`,
		`C:\Program Files\Other\x.exe`:    `C:\Program Files\Other\x.exe`,
		`C:\WindowsApps\x.exe`:            `C:\WindowsApps\x.exe`, // not inside C:\Windows
		`C:\Program Files\NOVERish\a.exe`: `C:\Program Files\NOVERish\a.exe`,
	}
	for in, want := range ok {
		got, err := CleanPath(in, protected)
		if err != nil || got != want {
			t.Errorf("CleanPath(%q) = %q, %v; want %q", in, got, err, want)
		}
	}
	bad := map[string]error{
		`game.exe`:                          ErrNotAbsolute,
		`\Games\game.exe`:                   ErrNotAbsolute,
		`C:game.exe`:                        ErrNotAbsolute,
		`C:\Games\..\Windows`:               ErrNotAbsolute,
		`\\?\C:\Games`:                      ErrBadChars, // ? is not allowed
		`\\.\pipe\x`:                        ErrNotAbsolute,
		`C:\`:                               ErrProtected,
		`D:\`:                               ErrProtected,
		`\\nas\share`:                       ErrProtected,
		`C:\Windows`:                        ErrProtected,
		`c:\windows\system32\svchost.exe`:   ErrProtected,
		`C:\Program Files`:                  ErrProtected, // holds NOVER
		`C:\Program Files\NOVER\noverd.exe`: ErrProtected,
		`C:\Games\game.exe:stream`:          ErrBadChars,
		`C:\Games\ga*me.exe`:                ErrBadChars,
		"C:\\Games\\a\x00b":                 ErrBadChars,
		`C:\Games\...\x.exe`:                ErrBadChars,
		`C:\Games\ \x.exe`:                  ErrBadChars,
		`C:\` + strings.Repeat("a", 1100):   ErrTooLong,
	}
	for in, want := range bad {
		if got, err := CleanPath(in, protected); !errors.Is(err, want) {
			t.Errorf("CleanPath(%.40q) = %q, %v; want %v", in, got, err, want)
		}
	}
}
