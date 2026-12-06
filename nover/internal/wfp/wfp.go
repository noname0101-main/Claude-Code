// Package wfp lets one program through the Windows firewall while a
// handle is open, using the Windows Filtering Platform.
//
// NOVER's kill switch and DNS leak protection are Windows Defender
// Firewall block rules. A block rule wins over every allow rule, so the
// connections noverd opens for programs that bypass the tunnel (split
// tunnelling) would be blocked too. PermitProgram adds "hard permit"
// filters for one program in a sublayer weighted above the firewall's:
// a hard permit clears the right of lower sublayers to block, so those
// connections pass while everything else stays blocked.
//
// The filters live in a dynamic WFP session: Windows removes them when the
// handle is closed or the process ends, even after a crash.
package wfp
