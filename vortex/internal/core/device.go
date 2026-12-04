package core

import (
	"errors"
	"fmt"
	"log/slog"
	"net/netip"
	"runtime"
	"slices"
	"sync"
	"sync/atomic"
	"time"
)

// TUN is a layer-3 virtual network device. Packets are read/written in
// batches; offset bytes of headroom precede each packet in its buffer.
type TUN interface {
	Read(bufs [][]byte, sizes []int, offset int) (int, error)
	Write(bufs [][]byte, offset int) (int, error)
	BatchSize() int
	Close() error
}

// ReceiveFunc reads up to len(bufs) datagrams into bufs, setting sizes[i]
// and eps[i] (the source) for each one.
type ReceiveFunc func(bufs [][]byte, sizes []int, eps []netip.AddrPort) (int, error)

// Bind is the UDP transport.
type Bind interface {
	// ReceiveFuncs returns one receive function per socket; each is driven
	// by its own goroutine.
	ReceiveFuncs() []ReceiveFunc
	// Send transmits all bufs to ep.
	Send(bufs [][]byte, ep netip.AddrPort) error
	BatchSize() int
	Close() error
}

// DontFragmentSetter is implemented by binds that can toggle the IP DF bit,
// which enables path MTU probing.
type DontFragmentSetter interface {
	SetDontFragment(on bool) error
}

// Role selects client (initiator) or server (responder) behaviour.
type Role int

// Roles.
const (
	RoleClient Role = iota
	RoleServer
)

func (r Role) String() string {
	if r == RoleServer {
		return "server"
	}
	return "client"
}

// Config configures a Device.
type Config struct {
	Role       Role
	PrivateKey PrivateKey
	TUN        TUN
	Bind       Bind
	Logger     *slog.Logger

	// MTU is the TUN device's current MTU. Default 1420.
	MTU int
	// PadMultiple pads data plaintext to a multiple of this many bytes
	// (never beyond the MTU). 0 or 1 disables it.
	PadMultiple int
	// RandomPadding adds up to this many random bytes of padding to each
	// data packet (never beyond the MTU). 0 disables it.
	RandomPadding int
	// LargeRxBuffers makes receive buffers 64 KiB so that a TUN with GRO
	// support can coalesce writes. Recommended on Linux.
	LargeRxBuffers bool
	// Workers is the number of crypto goroutines (default GOMAXPROCS).
	Workers int

	// AutoMTU enables path MTU probing (client only). The MTU is kept
	// within [MinMTU, MaxMTU] and applied through SetMTU.
	AutoMTU bool
	MinMTU  int
	MaxMTU  int
	SetMTU  func(mtu int) error

	// OnHandshake is called (client) after each completed handshake.
	OnHandshake func()
}

// PeerConfig describes a remote peer.
type PeerConfig struct {
	Name      string
	PublicKey PublicKey
	// AllowedIPs (server): inner source addresses accepted from this peer
	// and destinations routed to it.
	AllowedIPs []netip.Prefix
	// Endpoint (client): the server's address.
	Endpoint netip.AddrPort
	// PersistentKeepalive sends a keepalive when nothing was sent for this
	// long (client; keeps NAT mappings alive). 0 disables.
	PersistentKeepalive time.Duration
}

const (
	maxBatch          = 128
	defaultMTU        = 1420
	minMTU            = 1280
	cryptoQueueLen    = 1024
	peerQueueLen      = 256
	handshakeQueueLen = 1024
	poolBatches       = 64
	stagedBatches     = 4
)

// Device is a running Vortex endpoint.
type Device struct {
	cfg  Config
	log  *slog.Logger
	role Role
	tun  TUN
	bind Bind

	priv       PrivateKey
	pub        PublicKey
	preHashOwn [hashSize]byte // server: pre-message hash for its own key
	mac1Own    [hashSize]byte // key to verify mac1 of messages sent to us
	mask       masker
	cookies    *cookieChecker
	rl         *rateLimiter

	peers      atomic.Pointer[peerSet]
	clientPeer atomic.Pointer[Peer]
	indexes    indexTable

	mtu         atomic.Int32
	padMultiple int
	randomPad   int
	epoch       time.Time
	wallEpoch   time.Time

	cryptoQ   chan *batch
	hsQ       chan *hsJob
	hsTrigger chan *Peer
	pmtuKick  chan struct{}
	outPool   *batchPool
	inPool    *batchPool
	hsJobs    sync.Pool

	underLoadUntil atomic.Int64

	graveMu   sync.Mutex
	graveyard []*Keypair

	started   atomic.Bool
	closed    atomic.Bool
	stop      chan struct{}
	wgReaders sync.WaitGroup
	wgBg      sync.WaitGroup
	wgCrypto  sync.WaitGroup
	wgSeq     sync.WaitGroup
}

type peerSet struct {
	byKey  map[PublicKey]*Peer
	list   []*Peer
	routes routeTable
}

// routeTable maps inner destination addresses to peers (server).
type routeTable struct {
	hosts    map[netip.Addr]*Peer
	prefixes []routeEntry // sorted by prefix length, longest first
}

type routeEntry struct {
	prefix netip.Prefix
	peer   *Peer
}

func (rt *routeTable) lookup(a netip.Addr) *Peer {
	if p, ok := rt.hosts[a]; ok {
		return p
	}
	for i := range rt.prefixes {
		if rt.prefixes[i].prefix.Contains(a) {
			return rt.prefixes[i].peer
		}
	}
	return nil
}

// NewDevice creates a device. Add peers, then call Start.
func NewDevice(cfg Config) (*Device, error) {
	if cfg.TUN == nil || cfg.Bind == nil {
		return nil, errors.New("device: TUN and Bind are required")
	}
	if cfg.PrivateKey.IsZero() {
		return nil, errors.New("device: private key required")
	}
	if cfg.Logger == nil {
		cfg.Logger = slog.New(slog.DiscardHandler)
	}
	if cfg.MTU == 0 {
		cfg.MTU = defaultMTU
	}
	if cfg.MinMTU == 0 {
		cfg.MinMTU = minMTU
	}
	if cfg.MaxMTU == 0 {
		cfg.MaxMTU = cfg.MTU
	}
	if cfg.MTU < 576 || cfg.MaxMTU > 9000 || cfg.MinMTU > cfg.MaxMTU {
		return nil, fmt.Errorf("device: invalid MTU settings (%d, %d..%d)", cfg.MTU, cfg.MinMTU, cfg.MaxMTU)
	}
	if cfg.RandomPadding < 0 || cfg.RandomPadding > 1024 || cfg.PadMultiple < 0 || cfg.PadMultiple > 256 {
		return nil, errors.New("device: invalid padding settings")
	}
	if cfg.Workers <= 0 {
		cfg.Workers = runtime.GOMAXPROCS(0)
	}
	d := &Device{
		cfg:         cfg,
		log:         cfg.Logger,
		role:        cfg.Role,
		tun:         cfg.TUN,
		bind:        cfg.Bind,
		priv:        cfg.PrivateKey,
		padMultiple: cfg.PadMultiple,
		randomPad:   cfg.RandomPadding,
		epoch:       time.Now(),
		cryptoQ:     make(chan *batch, cryptoQueueLen),
		hsQ:         make(chan *hsJob, handshakeQueueLen),
		hsTrigger:   make(chan *Peer, 16),
		pmtuKick:    make(chan struct{}, 1),
		stop:        make(chan struct{}),
		rl:          newRateLimiter(),
	}
	d.cfg.PrivateKey.Zero() // the device keeps its own copy
	d.wallEpoch = d.epoch
	d.pub = d.priv.PublicKey()
	d.mac1Own = hashConcat(labelMAC1, d.pub[:])
	d.mtu.Store(int32(cfg.MTU))
	if d.role == RoleServer {
		d.preHashOwn = preMessageHash(d.pub)
		d.cookies = newCookieChecker(d.pub)
		d.mask = newMasker(d.pub)
	}
	d.hsJobs.New = func() any { return new(hsJob) }

	maxPayload := max(cfg.MaxMTU, cfg.MTU, 1500)
	outSize := headerSize + maxPayload + tagSize + 64
	inSize := outSize
	if cfg.LargeRxBuffers {
		inSize = 65536 + headerSize
	}
	d.outPool = newBatchPool(outSize, poolBatches)
	d.inPool = newBatchPool(inSize, poolBatches)
	d.peers.Store(&peerSet{byKey: map[PublicKey]*Peer{}, routes: routeTable{hosts: map[netip.Addr]*Peer{}}})
	return d, nil
}

// PublicKey returns the device's public key.
func (d *Device) PublicKey() PublicKey { return d.pub }

// MTU returns the current tunnel MTU.
func (d *Device) MTU() int { return int(d.mtu.Load()) }

func (d *Device) now() int64 { return int64(time.Since(d.epoch)) }

func (d *Device) wallTime(mono int64) time.Time {
	if mono == 0 {
		return time.Time{}
	}
	return d.wallEpoch.Add(time.Duration(mono))
}

// AddPeer registers a peer. Clients must have exactly one peer (the server).
func (d *Device) AddPeer(pc PeerConfig) (*Peer, error) {
	if d.started.Load() {
		return nil, errors.New("device: peers must be added before Start")
	}
	if pc.PublicKey.IsZero() {
		return nil, errors.New("peer: public key required")
	}
	if pc.PublicKey.Equal(d.pub) {
		return nil, errors.New("peer: public key equals our own")
	}
	old := d.peers.Load()
	if _, dup := old.byKey[pc.PublicKey]; dup {
		return nil, fmt.Errorf("peer %s: duplicate public key", pc.PublicKey.Short())
	}
	if d.role == RoleClient {
		if len(old.list) > 0 {
			return nil, errors.New("client: exactly one peer (the server) is supported")
		}
		if !pc.Endpoint.IsValid() {
			return nil, errors.New("client: server endpoint required")
		}
	}
	p, err := newPeer(d, pc)
	if err != nil {
		return nil, err
	}
	ns := &peerSet{
		byKey:  make(map[PublicKey]*Peer, len(old.byKey)+1),
		list:   append(slices.Clone(old.list), p),
		routes: routeTable{hosts: make(map[netip.Addr]*Peer)},
	}
	for k, v := range old.byKey {
		ns.byKey[k] = v
	}
	ns.byKey[pc.PublicKey] = p
	for _, q := range ns.list {
		for _, pfx := range q.allowed {
			pfx = pfx.Masked()
			if pfx.IsSingleIP() {
				if other, ok := ns.routes.hosts[pfx.Addr()]; ok && other != q {
					return nil, fmt.Errorf("peer %s: address %s already assigned to %s", p.name, pfx.Addr(), other.name)
				}
				ns.routes.hosts[pfx.Addr()] = q
			} else {
				ns.routes.prefixes = append(ns.routes.prefixes, routeEntry{pfx, q})
			}
		}
	}
	slices.SortStableFunc(ns.routes.prefixes, func(a, b routeEntry) int { return b.prefix.Bits() - a.prefix.Bits() })
	d.peers.Store(ns)
	if d.role == RoleClient {
		d.clientPeer.Store(p)
		d.mask = newMasker(pc.PublicKey)
	}
	return p, nil
}

func (d *Device) peerByKey(k PublicKey) *Peer { return d.peers.Load().byKey[k] }

// Start launches the device goroutines.
func (d *Device) Start() error {
	if d.role == RoleClient && d.clientPeer.Load() == nil {
		return errors.New("client: no server peer configured")
	}
	if !d.started.CompareAndSwap(false, true) {
		return errors.New("device: already started")
	}
	for range d.cfg.Workers {
		d.wgCrypto.Add(1)
		go d.routineCrypto()
	}
	for _, p := range d.peers.Load().list {
		p.start()
	}
	hsWorkers := max(1, min(4, d.cfg.Workers/2))
	for range hsWorkers {
		d.wgBg.Add(1)
		go d.routineHandshake()
	}
	d.wgBg.Add(1)
	go d.routineTimers()
	if d.role == RoleClient && d.cfg.AutoMTU {
		d.wgBg.Add(1)
		go d.routinePMTU(d.clientPeer.Load())
	}
	d.wgReaders.Add(1)
	go d.routineReadTUN()
	for _, fn := range d.bind.ReceiveFuncs() {
		d.wgReaders.Add(1)
		go d.routineReceive(fn)
	}
	if p := d.clientPeer.Load(); p != nil {
		d.wantHandshake(p)
	}
	d.log.Info("device started", "role", d.role.String(), "public_key", d.pub.Short(),
		"mtu", d.MTU(), "workers", d.cfg.Workers)
	return nil
}

// Close stops the device, closes the TUN and Bind, and wipes all keys.
func (d *Device) Close() error {
	if !d.closed.CompareAndSwap(false, true) {
		return nil
	}
	close(d.stop)
	err1 := d.tun.Close()
	err2 := d.bind.Close()
	d.wgReaders.Wait()
	d.wgBg.Wait()
	if d.started.Load() {
		close(d.cryptoQ)
		for _, p := range d.peers.Load().list {
			close(p.outQ)
			close(p.inQ)
		}
		d.wgCrypto.Wait()
		d.wgSeq.Wait()
	}
	for _, p := range d.peers.Load().list {
		p.wipe()
	}
	d.reapGraveyard(true)
	if d.cookies != nil {
		d.cookies.wipe()
	}
	d.priv.Zero()
	clear(d.mask.key[:])
	d.log.Info("device stopped")
	return errors.Join(err1, err2)
}

// retire removes a keypair from service; its keys are wiped once no batch
// is using it any more.
func (d *Device) retire(kp *Keypair) {
	if kp == nil || !kp.retired.CompareAndSwap(false, true) {
		return
	}
	d.indexes.remove(kp.localIndex, kp, nil)
	d.graveMu.Lock()
	d.graveyard = append(d.graveyard, kp)
	d.graveMu.Unlock()
}

func (d *Device) reapGraveyard(force bool) {
	d.graveMu.Lock()
	defer d.graveMu.Unlock()
	keep := d.graveyard[:0]
	for _, kp := range d.graveyard {
		if force || kp.inflight.Load() == 0 {
			kp.wipe()
		} else {
			keep = append(keep, kp)
		}
	}
	clear(d.graveyard[len(keep):])
	d.graveyard = keep
}

func (d *Device) underLoad() bool {
	now := d.now()
	if len(d.hsQ) >= cap(d.hsQ)/8 {
		d.underLoadUntil.Store(now + int64(time.Second))
		return true
	}
	return d.underLoadUntil.Load() > now
}

// wantHandshake asks the timer goroutine to start a handshake (client).
func (d *Device) wantHandshake(p *Peer) {
	if d.role != RoleClient || d.closed.Load() {
		return
	}
	select {
	case d.hsTrigger <- p:
	default:
	}
}

// PeerStatus is a snapshot of a peer for status reporting.
type PeerStatus struct {
	Name          string    `json:"name"`
	PublicKey     string    `json:"public_key"`
	Endpoint      string    `json:"endpoint,omitempty"`
	AllowedIPs    []string  `json:"allowed_ips,omitempty"`
	Connected     bool      `json:"connected"`
	LastHandshake time.Time `json:"last_handshake,omitzero"`
	LastReceive   time.Time `json:"last_receive,omitzero"`
	RxBytes       uint64    `json:"rx_bytes"`
	TxBytes       uint64    `json:"tx_bytes"`
	RxPackets     uint64    `json:"rx_packets"`
	TxPackets     uint64    `json:"tx_packets"`
	Dropped       uint64    `json:"dropped"`
}

// Status is a snapshot of the device.
type Status struct {
	Role      string       `json:"role"`
	PublicKey string       `json:"public_key"`
	MTU       int          `json:"mtu"`
	UnderLoad bool         `json:"under_load"`
	Peers     []PeerStatus `json:"peers"`
}

// Status returns a snapshot of the device state.
func (d *Device) Status() Status {
	st := Status{Role: d.role.String(), PublicKey: d.pub.String(), MTU: d.MTU(),
		UnderLoad: d.underLoadUntil.Load() > d.now()}
	now := d.now()
	for _, p := range d.peers.Load().list {
		ps := PeerStatus{
			Name:          p.name,
			PublicKey:     p.pub.String(),
			LastHandshake: d.wallTime(p.lastHandshake.Load()),
			LastReceive:   d.wallTime(p.lastRecv.Load()),
			RxBytes:       p.rxBytes.Load(),
			TxBytes:       p.txBytes.Load(),
			RxPackets:     p.rxPackets.Load(),
			TxPackets:     p.txPackets.Load(),
			Dropped:       p.dropped.Load(),
		}
		if ep := p.endpoint.Load(); ep != nil {
			ps.Endpoint = ep.String()
		}
		for _, a := range p.allowed {
			ps.AllowedIPs = append(ps.AllowedIPs, a.String())
		}
		if kp := p.current.Load(); kp != nil && kp.age(now) < RejectAfterTime {
			lr := p.lastRecv.Load()
			ps.Connected = lr != 0 && time.Duration(now-lr) < p.deadAfter()
		}
		st.Peers = append(st.Peers, ps)
	}
	return st
}
