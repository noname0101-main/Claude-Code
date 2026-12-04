# Vortex security notes

This document describes what Vortex is designed to protect against, how, and
where its limits are. Vortex is a personal project. **It has not had an
independent security audit.** Its building blocks are well studied (Noise IK
as used by WireGuard, and primitives from `golang.org/x/crypto`), but this
particular implementation is new code.

## What Vortex protects

| Threat | Protection |
|---|---|
| Eavesdropping on the network path (Wi-Fi, ISP, transit) | All tunneled packets are encrypted and authenticated with ChaCha20-Poly1305 under per-session keys. |
| Tampering, injection, truncation | Every packet carries a 16-byte Poly1305 tag over the payload and header. Packets with a bad tag are dropped silently. |
| Replay of data packets | 64-bit counters plus an 8128-entry sliding window. Each counter is accepted at most once, and anything older than the window is dropped. |
| Replay of handshakes | The initiation carries an encrypted timestamp. The server requires it to strictly increase per client and rate-limits initiations per client (20 ms). |
| Impersonating the server or a client | Noise `IK`: both sides prove possession of their static X25519 key. A client only completes a handshake with the server key in its config, and the server only accepts public keys listed as peers. |
| Compromise of long-term keys later on (forward secrecy) | Session keys come from ephemeral X25519 keys and are rotated every 120 s (or after 2^60 messages). Old session keys are erased, and sessions are hard-expired after 180 s. A stolen static key does not decrypt recorded past traffic. |
| A client spoofing other clients' tunnel addresses | The server drops decrypted packets whose source address is outside that peer's `allowed_ips`, and routes return traffic only by `allowed_ips`. |
| Handshake CPU exhaustion (DoS) | Checks run cheapest first, and X25519 only happens after all of them: (1) the masked header must be structurally valid; (2) a MAC1 keyed with the server's public key, so random traffic is rejected at the cost of one BLAKE2s; (3) under load, a MAC2 cookie bound to the sender's IP and port, which proves the sender can receive at that address (cookie replies are encrypted, cost no DH, and are never larger than the request); (4) per-source token buckets (/64 for IPv6) and a bounded queue. |
| Amplification / reflection | No reply is ever larger than the packet that caused it, and unauthenticated packets get no reply at all (except cookie replies under load, which are smaller than the request). |
| Port scanning and fingerprinting | The server never answers anything without a valid MAC1, which requires knowing its public key. Every byte on the wire looks random: headers and ephemeral keys are XORed with a keystream derived from the server public key, there are no magic bytes, and handshake sizes are randomized. |
| Leaks when the tunnel drops | Optional fail-closed kill switch: firewall rules (nftables/iptables, pf, Windows Firewall block rules) that let only tunnel traffic and the encrypted UDP flow to the server out. They also stay in place if Vortex crashes. |
| DNS leaks | DNS is pointed at resolvers through the tunnel. With the kill switch on, DNS outside the tunnel is blocked. On Windows it is blocked whenever the tunnel sets DNS servers. |
| Local attackers (other users on the machine) | Config files with keys must be `0600` (Unix) or not readable by broad groups (Windows ACL), or Vortex refuses to start. The control socket is owner-only (`0600`, in a `0700` directory or under an ACL limited to Administrators and SYSTEM). |
| Exploitation of the server's packet path | Privilege separation: the packet engine (which parses all untrusted input) runs as an unprivileged user with no capabilities, `no_new_privs`, and no access to the config file. Only the setup parent runs as root, and it parses no network input. The provided systemd unit sandboxes the parent as well. All parsers are fuzzed. |

### Key handling

* Private keys are only ever read from 0600 files (or ACL-restricted files on
  Windows) and are wiped from memory after use. That covers the static key
  copies, ephemeral keys, the chaining key and hash, the raw transport keys,
  and the expanded keys inside the AEAD objects when a session ends or
  Vortex shuts down.
* Keys, plaintext and packet contents are never logged. Logs contain only
  shortened public keys, addresses and counters. The integration test
  verifies that private keys never appear in the logs.
* The server passes its private key to the unprivileged engine over a pipe,
  never in arguments or the environment.
* Key and MAC comparisons are constant-time.
* X25519 results that are all zero (low-order points) are rejected.

### Cryptographic construction

* Handshake: `Noise_IK_25519_ChaChaPoly_BLAKE2s`, prologue `vortex-v1`.
  Tests cross-check the implementation byte for byte against
  `github.com/flynn/noise` in both directions.
* Transport: ChaCha20-Poly1305 with nonce = 32 zero bits followed by the
  64-bit little-endian counter. The associated data is the 16-byte
  (unmasked) header. Keys are never reused across sessions.
* Header masking: ChaCha20 keyed with `BLAKE2s("vortex-v1 mask" || server
  public key)`, using the datagram's trailing 12 bytes (an AEAD tag or a MAC)
  as the nonce. **This is obfuscation, not encryption.** Anyone who knows the
  server public key can unmask headers, but cannot read or forge packets.

## What Vortex does NOT protect against

* **Traffic analysis.** Packet timing, sizes (padding only rounds to 16 bytes
  by default) and volume remain visible. An observer can tell that you are
  talking to your VPS and roughly how much.
* **Determined censorship.** Masking defeats simple fingerprinting by fixed
  bytes. A censor who knows the server public key, or who blocks unknown UDP,
  can still block Vortex. There is no TCP/TLS fallback and no traffic shaping.
* **A compromised endpoint.** Malware on the client or a compromised VPS sees
  all traffic. The VPS (and its hosting provider) sees your traffic in
  plaintext as it exits to the internet, just like any VPN exit. Use
  end-to-end encryption (HTTPS) as usual.
* **The destination sites.** They see the VPS (or your range's) address.
  Browser fingerprinting, cookies and logins still identify you.
* **Availability.** Anyone who can drop packets on the path, or flood the
  VPS's bandwidth, can stop the tunnel. Vortex only protects the CPU from
  handshake floods.
* **Quantum computers.** X25519 is not post-quantum. Traffic recorded today
  could be decrypted by a future quantum computer. There is no PSK or
  hybrid-PQ mode yet.
* **Theft of a client key.** Whoever holds a client's config file can connect
  as that client until you remove its `[[peer]]` from the server and restart.
  Protect the files, and use one key per device.
* **Leaks without the kill switch.** If the kill switch is off and the tunnel
  is down, traffic flows normally outside the tunnel. Programs that bind to a
  specific interface may also bypass the routes. Enable `kill_switch` if this
  matters to you.
* **The Linux client's DNS fallback.** On systems without systemd-resolved,
  `/etc/resolv.conf` is rewritten. Software that watches the file, such as
  NetworkManager, may change it back while connected. The kill switch still
  blocks DNS outside the tunnel in that case.

## Platform caveats

* The Linux client and server are tested end to end in network namespaces.
  The **macOS and Windows clients are compiled and statically checked but not
  yet tested on real systems**, so verify their kill switch and DNS behaviour
  yourself before relying on them.
* The Windows kill switch uses Windows Defender Firewall. It only works while
  the firewall service runs: Vortex enables any disabled firewall profile
  while connected and restores it afterwards. Vortex cannot enforce it
  against an administrator who changes firewall settings, or against software
  that installs its own WFP filters.
* The macOS kill switch is a pf anchor under `com.apple/`. It depends on the
  stock `/etc/pf.conf` evaluating `com.apple/*` anchors, which is the default.

## Reporting

This is a personal project. If you find a vulnerability, open a private
security advisory on the repository, or contact the owner directly rather
than filing a public issue.
