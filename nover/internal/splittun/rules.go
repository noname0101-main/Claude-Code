package splittun

import (
	"errors"
	"strings"
	"unicode"
)

// MaxRules is the most programs and folders that may bypass the tunnel.
const MaxRules = 64

// maxPathLen is generous for Windows long paths but bounds memory.
const maxPathLen = 1024

// Rules decide which programs bypass the tunnel. A rule is the full path
// of a program, or of a folder: a folder covers every program inside it,
// at any depth. Paths are Windows paths and compared without regard to
// case, the way Windows compares them.
type Rules struct {
	paths []string // normalised
}

// NewRules returns rules for already validated paths (see CleanPath).
func NewRules(paths []string) Rules {
	r := Rules{}
	for _, p := range paths {
		if n := normalise(p); n != "" {
			r.paths = append(r.paths, n)
		}
	}
	return r
}

// Len is the number of rules.
func (r Rules) Len() int { return len(r.paths) }

// Match reports whether the program at path bypasses the tunnel.
func (r Rules) Match(program string) bool {
	p := normalise(program)
	if p == "" {
		return false
	}
	for _, rule := range r.paths {
		if within(p, rule) {
			return true
		}
	}
	return false
}

// within reports whether p is rule or lies inside the folder rule.
func within(p, rule string) bool {
	return p == rule || (strings.HasPrefix(p, rule) && p[len(rule)] == '\\')
}

// normalise lower-cases a Windows path, uses backslashes, removes repeated
// and trailing separators and resolves "." segments. It returns "" for a
// path with ".." segments: rules must name the place they mean.
func normalise(p string) string {
	p = strings.ReplaceAll(strings.TrimSpace(p), "/", `\`)
	unc := strings.HasPrefix(p, `\\`)
	var out []string
	for _, seg := range strings.Split(p, `\`) {
		switch seg {
		case "", ".":
			continue
		case "..":
			return ""
		}
		out = append(out, strings.ToLower(seg))
	}
	if len(out) == 0 {
		return ""
	}
	s := strings.Join(out, `\`)
	if unc {
		return `\\` + s
	}
	return s
}

// Errors from CleanPath.
var (
	ErrNotAbsolute = errors.New("not a full path (for example C:\\Games\\game.exe)")
	ErrTooLong     = errors.New("path too long")
	ErrBadChars    = errors.New("path has characters Windows does not allow")
	ErrProtected   = errors.New("this folder cannot bypass the VPN")
)

// CleanPath checks a path chosen by the user and returns it tidied, with
// its original letter case. A path must be absolute (a drive letter or a
// network share). It may not be, contain or lie inside one of protected:
// the Windows folder (whose system services include the DNS client, so
// DNS stays in the tunnel) and NOVER's own folder (NOVER always uses the
// tunnel).
func CleanPath(p string, protected []string) (string, error) {
	p = strings.ReplaceAll(strings.TrimSpace(p), "/", `\`)
	if len(p) > maxPathLen {
		return "", ErrTooLong
	}
	for _, r := range p {
		if r < 0x20 || strings.ContainsRune(`<>"|?*`, r) || r == unicode.ReplacementChar {
			return "", ErrBadChars
		}
	}
	var prefix, rest string
	switch {
	case len(p) >= 3 && isLetter(p[0]) && p[1] == ':' && p[2] == '\\':
		prefix, rest = strings.ToUpper(p[:1])+`:\`, p[3:]
	case strings.HasPrefix(p, `\\`) && !strings.HasPrefix(p, `\\?\`) && !strings.HasPrefix(p, `\\.\`):
		prefix, rest = `\\`, p[2:]
	default:
		return "", ErrNotAbsolute
	}
	if strings.Contains(rest, ":") {
		return "", ErrBadChars // alternate data streams and stray drive letters
	}
	var segs []string
	for _, seg := range strings.Split(rest, `\`) {
		switch seg {
		case "", ".":
			continue
		case "..":
			return "", ErrNotAbsolute
		}
		if strings.TrimRight(seg, ". ") == "" {
			return "", ErrBadChars
		}
		segs = append(segs, seg)
	}
	if len(segs) == 0 || (prefix == `\\` && len(segs) < 3) {
		// A whole drive (which holds the Windows folder) or a whole
		// network share is too broad.
		return "", ErrProtected
	}
	clean := prefix + strings.Join(segs, `\`)
	n := normalise(clean)
	for _, pr := range protected {
		q := normalise(pr)
		if q != "" && (within(n, q) || within(q, n)) {
			return "", ErrProtected
		}
	}
	return clean, nil
}

func isLetter(b byte) bool { return (b|0x20) >= 'a' && (b|0x20) <= 'z' }
