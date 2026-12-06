// Package wfp is NOVER's kill switch in the Windows Filtering Platform,
// used while split tunnelling is on.
//
// The usual Windows kill switch is a Windows Defender Firewall block rule
// (see internal/netcfg). Nothing can let a connection past such a rule: a
// "hard permit" filter for noverd.exe in a sublayer weighted above the
// firewall's did not (tried on GitHub's Windows runner), because the
// firewall's block filters veto it. With split tunnelling, noverd opens
// connections outside the tunnel for the programs the user chose, so the
// firewall rule would block them.
//
// So while split tunnelling is on, the same block (an outgoing connection
// whose local address is not the tunnel's and whose remote address is not
// an exception) is a WFP filter in NOVER's own sublayer, with a permit for
// noverd.exe at a higher weight in the same sublayer: within a sublayer,
// the matching filter with the highest weight decides. Windows Defender
// Firewall's own rules (the user's and the DNS leak protection) still
// apply on top.
//
// The filters are persistent, like the firewall rules: if noverd dies
// they stay, and the computer stays fail-closed until noverd starts again
// (its start-up cleanup calls Remove) or `noverd cleanup` runs.
package wfp

import "net/netip"

// Range is an inclusive address range of one family.
type Range struct{ From, To netip.Addr }

// KillSwitch describes the filters.
type KillSwitch struct {
	// Program is the full path of the program whose connections are never
	// blocked (noverd.exe).
	Program string
	// An outgoing connection is blocked when its local address is in one
	// of Local and its remote address in one of Remote. Both hold IPv4 and
	// IPv6 ranges; each family is matched separately.
	Local, Remote []Range
}
