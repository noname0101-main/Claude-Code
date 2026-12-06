# NOVER — design plan

NOVER is a point-to-multipoint layer-3 VPN over UDP. Clients (Windows, Linux,
macOS) tunnel IPv4+IPv6 to a Linux server, which forwards/NATs to the internet.

## Architecture

```
cmd/nover            CLI: genkey | pubkey | genconfig | server | up | down | status | cleanup
internal/core         protocol + packet engine. Pure Go, no OS code (gomobile-ready).
  keys.go crypto.go   X25519 keys, HMAC/HKDF-BLAKE2s, wipeable AEADs (x/crypto)
  noise.go            Noise_IK_25519_ChaChaPoly_BLAKE2s (zeroizes all state)
  packet.go           wire format, header masking, padding
  cookie.go           MAC1/MAC2, cookie replies, cookie secret rotation
  ratelimit.go        per-source token buckets for handshake initiations
  replay.go           sliding replay window, RFC 6479 ring (8128 usable bits)
  keypair.go          transport keys, counters, key wiping, sharded
                      copy-on-write index table (lock-free reads)
  device.go           interfaces TUN / Bind (implemented outside core), device
  pipeline.go         TUN->encrypt->UDP and UDP->decrypt->TUN batch pipelines
  handshake.go        handshake processing, DoS ladder
  peer.go timers.go   per-peer state, keepalive, rekey, roaming, PMTU probing
internal/tunnel       own TUN layer: Linux /dev/net/tun (vnet_hdr, TSO split), macOS utun,
                      Windows Wintun driver through NOVER's own wintun.dll binding
internal/udp          Bind: Linux raw recvmmsg/sendmmsg (zero-alloc), portable fallback
internal/netcfg       OS network setup behind an interface: addresses, routes, DNS,
                      kill switch (client); forwarding + nftables/iptables NAT (server)
internal/config       TOML config, validation, 0600 permission enforcement
internal/control      local control socket (status / disconnect), JSON, 0600
```

Pipeline (per device, modelled on proven batch designs):

* 1 TUN reader goroutine → reads batches (up to 128 pkts, Linux GSO split),
  routes each packet to a peer, reserves nonces with one atomic add per batch,
  pushes the batch to (a) the shared crypto queue and (b) the peer's FIFO queue.
* `GOMAXPROCS` crypto workers encrypt/decrypt whole batches in place.
* Per-peer sequential sender/receiver goroutine waits for each batch in FIFO
  order → order preserved per peer (no TCP reordering), then `sendmmsg` /
  TUN batch write (Linux GRO coalescing via 64 KiB buffers).
* UDP reader goroutine per socket (`recvmmsg`); handshakes go to a bounded
  handshake queue served by separate workers, data goes to the crypto path.
* Packet path uses only atomics + channels: keypairs are `atomic.Pointer`,
  the index table is 64 shards of copy-on-write maps, counters are atomic,
  the replay window is owned by the single per-peer receive goroutine.
* Buffers and batches come from bounded pools; no allocation per packet.
* Packets read while a client has no session are staged (at most 4 batches,
  oldest dropped). Exactly one goroutine flushes them (CAS flag), and the TUN
  reader queues behind staged packets until the flush is done, so packets
  never overtake each other across a (re)connect, without a lock.

## Protocol

Handshake: `Noise_IK_25519_ChaChaPoly_BLAKE2s`, prologue `nover-v1`.
Initiator = client (knows server static key). Msg1 payload = 12-byte
timestamp (anti-replay of initiations, monotonic per peer). Msg2 payload empty.
Split() gives initiator-send / responder-send keys. Mutual auth via static
keys (es/ss/se), forward secrecy via ephemerals (ee/es/se).

Wire format — every datagram: `masked_header(16) || body`. No field is in the
clear: the header (and, for handshakes, the 32-byte ephemeral key) is XORed
with a ChaCha20 keystream keyed by `Km = BLAKE2s("nover-v1 mask" || server_pub)`
and nonced by the last 12 bytes of the datagram (always an AEAD tag or MAC,
i.e. pseudo-random). Without the server public key every byte looks random.

```
header (unmasked): type(1) | zero(3) | idx(4 LE) | 8 type-specific bytes
 1 init     : sender_idx | 0…          body: e(32,masked) s_enc(48) ts_enc(28) pad(rand) mac2(16) mac1(16)
 2 response : recv_idx   | sender_idx  body: e(32,masked) empty_enc(16) pad(rand) mac1(16)
 3 cookie   : recv_idx   | 0…          body: nonce(24) XChaCha20Poly1305(cookie16 || pad)(…+16)
 4 data     : recv_idx   | counter(8)  body: ChaCha20Poly1305(K, nonce=0^4||LE64(ctr), AD=header, P || pad)
```

* Zero bytes in the header are validated after unmasking (cheap reject).
* mac1 = keyed-BLAKE2s-128(HASH("nover-v1 mac1"||receiver_pub), msg); checked
  before any X25519. mac2 = MAC(cookie, msg||mac1); required only under load.
  Without a cookie, mac2 is random bytes (no fixed zero field on the wire).
* Data plaintext `P` is an IP packet (nibble 4/6; real length from IP header)
  or a control message (0x00 keepalive/padding, 0x01 PMTU probe, 0x02 probe
  ack). Padding: plaintext to a multiple of 16 (default), plus optional random
  padding; handshakes/keepalives always get random padding (sizes vary).
* Overhead: 32 bytes + outer IP/UDP. MTU 1420 default.

Session lifecycle: rekey after 120 s or 2^60 msgs (initiator), reject keys after
180 s or 2^64-2^13-1 msgs; handshake retry every 5 s (+jitter) forever
(auto-reconnect); responder promotes a new keypair after the first data packet
under it (key confirmation); initiator sends an immediate keepalive.
Keepalive default 25 s (client), passive keepalive on the server; dead-peer
detection after 15 s without reply → new handshake. Roaming: server updates
the peer endpoint from every authenticated packet.

DoS: (1) masked-header sanity → (2) mac1 (BLAKE2s, cheap) → (3) when the
handshake queue is >1/8 full, mac2/cookie required (cookie = MAC(secret rotated
every 120 s, src ip:port)), reply with encrypted cookie, no DH → (4) per-IP token
bucket (20/s, burst 5) + bounded queue → only then X25519. Unknown indices and
bad tags are dropped silently (no oracle). No amplification: a response or
cookie reply is never larger than the initiation that triggered it.

## Threat model (summary — details in SECURITY.md)

Protects: confidentiality/integrity of tunneled traffic against on-path
attackers; peer authentication; replay; forward secrecy for past sessions if
static keys leak; handshake CPU-exhaustion DoS; casual protocol fingerprinting.
Does not protect: traffic analysis (timing/volume), a censor who knows the
server public key, endpoint compromise, availability against a volumetric
flood or an on-path dropper, post-quantum adversaries recording traffic.

## Tradeoffs and defaults chosen (safest sensible)

* Own Noise IK implementation instead of flynn/noise at runtime: needed to zero
  ephemeral/chaining keys and keep zero-alloc; cross-checked against
  flynn/noise byte-for-byte in tests (flynn/noise is a test-only dependency).
* Plain IK (as specified), no PSK mode. PQ-hybrid is future work.
* Only clients initiate handshakes (server may not know a client's address).
* Header masking key derives from the server public key: obfuscation, not
  secrecy. Ephemeral keys are masked too (curve points are distinguishable
  from random otherwise). Not a full anti-censorship transport (no Elligator,
  timing patterns remain).
* Data random padding is off by default (throughput); block-16 padding is on.
* Server: privilege separation. Root parent creates TUN, NAT, sockets, control
  socket, then re-execs an unprivileged worker (default user `nobody`,
  no capabilities, `PR_SET_NO_NEW_PRIVS`) that gets the fds + config over a
  pipe. Parent only waits and undoes NAT/sysctls on exit (also after a worker
  crash). The worker cannot change MTU/routes (server MTU is static).
* Client keeps privileges (it must manage routes/DNS/MTU while roaming).
* Firewall backend: nftables (single `inet nover` table, atomic load/delete),
  iptables fallback with dedicated chains. Peer-to-peer forwarding off.
* Kill switch is fail-closed: if the client crashes the rules stay until
  `nover cleanup` or the next `nover up`. Backends: nftables table
  (iptables fallback) on Linux, a pf anchor under `com.apple/` on macOS, and
  Windows Defender Firewall *block* rules on Windows (they override any allow
  rule; matched on local address != tunnel address, so no interface list is
  needed). Windows also always blocks DNS outside the tunnel when DNS is
  configured (smart multi-homed name resolution would leak it otherwise).
* A hostname endpoint is re-resolved when no handshake succeeded for 2 min.
* MTU: 1420 ceiling; client auto-lowers/raises via DF-probes inside the tunnel
  (1280 floor). All candidate sizes are probed in parallel (coarse grid, then
  a fine one), so discovery takes a few round trips (~0.1 s on a LAN), not a
  timeout per size. If no probe is acknowledged the MTU is left unchanged.
  Runs after the first handshake, on network changes and every 10 min.
  Server clamps TCP MSS to route MTU.
* Default port 51443/udp (configurable; 443 blends with QUIC if unused).
* Config files must be mode 0600/0400 (no group/other bits) on Unix; on
  Windows the file's ACL is checked to not grant Everyone/Users access.
* Linux client full-tunnel uses fwmark policy routing (robust to roaming);
  macOS/Windows use split default routes + endpoint bypass.

## Verification plan

Unit tests (handshake incl. flynn interop, replay window, rekey/expiry,
cookies under load, malformed packets), fuzzing of the packet parser and
receive path, `go test -bench` for crypto and an in-process loopback
throughput test, Linux netns integration test (ping, iperf3, roaming,
restart/reconnect, MTU probe, NAT cleanup), `go vet` + `staticcheck`,
cross-compile all targets.

Environment limitation noted: the build box kernel has IPv6 compiled out, so
the netns test exercises IPv4 only; IPv6 paths are covered by unit tests.
Windows/macOS code is compiled, vetted and staticchecked but cannot be
run-tested here (no such machines available): treat those clients as beta.

## The NOVER service

This plan covers the protocol and the engine. The service built around it
(API, managed nodes, `noverd`, the apps and the admin dashboard) is
described in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md); what is finished
and what is not is tracked in [DEVELOPMENT.md](DEVELOPMENT.md).
