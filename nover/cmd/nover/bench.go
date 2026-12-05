package main

import (
	"bufio"
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/netip"
	"os"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/core"
	"github.com/noname0101-main/Claude-Code/nover/internal/udp"
)

// cmdBench measures what this machine can carry as a NOVER node: tunnel
// throughput through the real data path, handshakes per second, memory per
// device and (optionally) the internet download speed. It changes nothing
// and does not touch a running server, but it loads every CPU core while it
// runs.
func cmdBench(args []string) error {
	fs := newFlagSet("bench", "[-seconds N] [-download URL [-streams N]] [-peers N]")
	seconds := fs.Int("seconds", 10, "how long to measure tunnel throughput")
	download := fs.String("download", "", "http(s) URL of a large file to measure the download speed (read for at most 15 s, then discarded)")
	streams := fs.Int("streams", 4, "parallel connections for -download")
	peers := fs.Int("peers", 10000, "number of made-up devices for the memory measurement")
	if err := parseFlags(fs, args); err != nil {
		return err
	}
	if *seconds < 2 || *seconds > 120 {
		return errors.New("-seconds must be between 2 and 120")
	}
	if *peers < 100 || *peers > 1_000_000 {
		return errors.New("-peers must be between 100 and 1000000")
	}
	if *streams < 1 || *streams > 32 {
		return errors.New("-streams must be between 1 and 32")
	}

	fmt.Println("NOVER benchmark. It uses every CPU core for about", *seconds+10, "seconds;")
	fmt.Println("people connected to this server may notice it meanwhile.")
	fmt.Println()
	cpu, total, avail := machineInfo()
	fmt.Println("Machine")
	fmt.Printf("  CPU      %d cores, %s (%s/%s)\n", runtime.NumCPU(), cpu, runtime.GOOS, runtime.GOARCH)
	if total > 0 {
		fmt.Printf("  Memory   %s total, %s available\n", gigabytes(total), gigabytes(avail))
	}
	fmt.Println()

	fmt.Printf("1. Tunnel throughput (%d s, 1420-byte packets over UDP on 127.0.0.1)\n", *seconds)
	tp, err := benchPipeline(time.Duration(*seconds) * time.Second)
	if err != nil {
		fmt.Println("   failed:", err)
	} else {
		fmt.Printf("   %.2f Gbit/s, %s packets/s, %.1f%% lost\n", tp.gbps, group(int64(tp.pps)), tp.lossPct)
		fmt.Println("   Both ends run here, so this machine also does the client's encryption.")
	}
	fmt.Println()

	fmt.Println("2. New connections (server side of the handshake)")
	hs, err := core.HandshakeRate(2 * time.Second)
	if err != nil {
		fmt.Println("   failed:", err)
	} else {
		fmt.Printf("   %s per second on one core\n", group(int64(hs)))
	}
	fmt.Println()

	fmt.Printf("3. Memory per device (%s made-up devices)\n", group(int64(*peers)))
	idle, errIdle := core.PeerMemory(*peers, false)
	active, errActive := core.PeerMemory(min(*peers, 5000), true)
	if errIdle != nil || errActive != nil {
		fmt.Println("   failed:", errors.Join(errIdle, errActive))
	} else {
		fmt.Printf("   registered: %s each; connected (after a handshake): %s each\n", kilobytes(idle), kilobytes(active))
	}
	fmt.Println()

	var linkMbps float64
	if *download != "" {
		fmt.Printf("4. Internet download speed (%d connections, 15 s)\n", *streams)
		mbps, n, err := benchDownload(*download, *streams, 15*time.Second)
		if err != nil && n == 0 {
			fmt.Println("   failed:", err)
		} else {
			linkMbps = mbps
			fmt.Printf("   %s Mbit/s (%s MB in the test)\n", group(int64(mbps)), group(n/1_000_000))
		}
		fmt.Println()
	}

	fmt.Println("Estimate")
	limit := 0.0
	if tp.gbps > 0 {
		limit = tp.gbps * 1000
		fmt.Printf("  CPU: about %s Mbit/s of VPN traffic in total (measurement 1).\n", group(int64(limit)))
	}
	if linkMbps > 0 {
		fmt.Printf("  Internet: about %s Mbit/s download (measurement 4).\n", group(int64(linkMbps)))
		if limit == 0 || linkMbps < limit {
			limit = linkMbps
		}
	} else {
		fmt.Println("  Internet: not measured (add -download URL). The provider's port speed")
		fmt.Println("  is often the real limit.")
	}
	if limit > 0 {
		fmt.Printf("  Limit for all users together: about %s Mbit/s.\n", group(int64(limit)))
		fmt.Println("  Users at the same moment, if each one uses on average:")
		for _, u := range []struct {
			mbps float64
			what string
		}{{1, "web and music"}, {5, "HD video"}, {25, "4K video, big downloads"}} {
			fmt.Printf("    %4.0f Mbit/s (%s): about %s\n", u.mbps, u.what, group(int64(limit/u.mbps)))
		}
		fmt.Println("  Most people use far less on average than their peak, so the number of")
		fmt.Println("  accounts a node can serve is larger than the number online at once.")
	}
	if hs > 0 {
		fmt.Printf("  New connections: about %s per second.\n", group(int64(hs)*int64(max(1, min(4, runtime.NumCPU()/2)))))
	}
	if errIdle == nil && errActive == nil && avail > 0 && idle > 0 && active > 0 {
		budget := float64(avail) / 2 // leave half for the system, buffers and the server itself
		fmt.Printf("  Memory: half the free memory holds about %s registered devices,\n", group(int64(budget/idle)))
		fmt.Printf("  or about %s connected at once.\n", group(int64(budget/active)))
	}
	return nil
}

type pipelineResult struct {
	gbps, pps, lossPct float64
}

// benchPipeline runs a client and a server device over UDP on loopback and
// measures what arrives at the server's TUN: the same code path (batching,
// parallel ChaCha20-Poly1305, recvmmsg/sendmmsg, replay and source checks)
// a node runs for every packet.
func benchPipeline(d time.Duration) (pipelineResult, error) {
	const size = 1420
	loop := netip.MustParseAddr("127.0.0.1")
	srvKey, err := core.GeneratePrivateKey()
	if err != nil {
		return pipelineResult{}, err
	}
	cliKey, err := core.GeneratePrivateKey()
	if err != nil {
		return pipelineResult{}, err
	}
	srvBind, err := udp.Open(udp.Options{ListenAddrs: []netip.Addr{loop}})
	if err != nil {
		return pipelineResult{}, err
	}
	cliBind, err := udp.Open(udp.Options{ListenAddrs: []netip.Addr{loop}})
	if err != nil {
		srvBind.Close()
		return pipelineResult{}, err
	}
	pkt := make([]byte, size)
	pkt[0] = 0x45
	binary.BigEndian.PutUint16(pkt[2:4], size)
	pkt[9] = 17
	copy(pkt[12:16], []byte{10, 77, 0, 2})
	copy(pkt[16:20], []byte{10, 99, 0, 1})
	gen := &genTUN{pkt: pkt, closed: make(chan struct{})}
	sink := &sinkTUN{closed: make(chan struct{})}

	srv, err := core.NewDevice(core.Config{Role: core.RoleServer, PrivateKey: srvKey, TUN: sink, Bind: srvBind, PadMultiple: 16, LargeRxBuffers: true})
	if err != nil {
		cliBind.Close()
		srvBind.Close()
		return pipelineResult{}, err
	}
	defer srv.Close()
	cli, err := core.NewDevice(core.Config{Role: core.RoleClient, PrivateKey: cliKey, TUN: gen, Bind: cliBind, PadMultiple: 16})
	if err != nil {
		cliBind.Close()
		return pipelineResult{}, err
	}
	defer cli.Close()
	if _, err := srv.AddPeer(core.PeerConfig{PublicKey: cliKey.PublicKey(), AllowedIPs: []netip.Prefix{netip.MustParsePrefix("10.77.0.2/32")}}); err != nil {
		return pipelineResult{}, err
	}
	if _, err := cli.AddPeer(core.PeerConfig{PublicKey: srvKey.PublicKey(), Endpoint: netip.AddrPortFrom(loop, srvBind.LocalPort())}); err != nil {
		return pipelineResult{}, err
	}
	if err := srv.Start(); err != nil {
		return pipelineResult{}, err
	}
	if err := cli.Start(); err != nil {
		return pipelineResult{}, err
	}

	gen.run.Store(true)
	deadline := time.Now().Add(5 * time.Second)
	for sink.pkts.Load() == 0 {
		if time.Now().After(deadline) {
			gen.run.Store(false)
			return pipelineResult{}, errors.New("no session between the two test devices")
		}
		time.Sleep(time.Millisecond)
	}
	time.Sleep(time.Second) // warm up
	sent0, pkts0, bytes0, t0 := gen.sent.Load(), sink.pkts.Load(), sink.bytes.Load(), time.Now()
	time.Sleep(d)
	sent1, pkts1, bytes1, t1 := gen.sent.Load(), sink.pkts.Load(), sink.bytes.Load(), time.Now()
	gen.run.Store(false)

	secs := t1.Sub(t0).Seconds()
	r := pipelineResult{
		gbps: float64(bytes1-bytes0) * 8 / secs / 1e9,
		pps:  float64(pkts1-pkts0) / secs,
	}
	if sent := sent1 - sent0; sent > 0 {
		r.lossPct = max(0, 100*float64(sent-(pkts1-pkts0))/float64(sent))
	}
	return r, nil
}

// genTUN hands the client device copies of one packet as fast as it reads.
type genTUN struct {
	pkt    []byte
	run    atomic.Bool
	sent   atomic.Int64
	closed chan struct{}
	once   sync.Once
}

func (g *genTUN) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	for {
		select {
		case <-g.closed:
			return 0, os.ErrClosed
		default:
		}
		if !g.run.Load() {
			time.Sleep(time.Millisecond)
			continue
		}
		n := min(len(bufs), 64)
		for i := range n {
			sizes[i] = copy(bufs[i][offset:], g.pkt)
		}
		g.sent.Add(int64(n))
		return n, nil
	}
}
func (g *genTUN) Write(bufs [][]byte, _ int) (int, error) { return len(bufs), nil }
func (g *genTUN) BatchSize() int                          { return 64 }
func (g *genTUN) Close() error {
	g.once.Do(func() { close(g.closed) })
	return nil
}

// sinkTUN counts what the server device delivers.
type sinkTUN struct {
	pkts, bytes atomic.Int64
	closed      chan struct{}
	once        sync.Once
}

func (s *sinkTUN) Read([][]byte, []int, int) (int, error) {
	<-s.closed
	return 0, os.ErrClosed
}
func (s *sinkTUN) Write(bufs [][]byte, offset int) (int, error) {
	var b int64
	for _, p := range bufs {
		b += int64(len(p) - offset)
	}
	s.pkts.Add(int64(len(bufs)))
	s.bytes.Add(b)
	return len(bufs), nil
}
func (s *sinkTUN) BatchSize() int { return 128 }
func (s *sinkTUN) Close() error {
	s.once.Do(func() { close(s.closed) })
	return nil
}

// benchDownload reads url over streams parallel connections for at most
// limit and returns the combined Mbit/s and bytes. One TCP connection
// rarely fills a fast port on its own.
func benchDownload(url string, streams int, limit time.Duration) (float64, int64, error) {
	if !strings.HasPrefix(url, "http://") && !strings.HasPrefix(url, "https://") {
		return 0, 0, errors.New("the URL must start with http:// or https://")
	}
	ctx, cancel := context.WithTimeout(context.Background(), limit)
	defer cancel()
	var (
		total atomic.Int64
		wg    sync.WaitGroup
		mu    sync.Mutex
		errs  []error
	)
	start := time.Now()
	for range streams {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if err := downloadOnce(ctx, url, &total); err != nil {
				mu.Lock()
				errs = append(errs, err)
				mu.Unlock()
			}
		}()
	}
	wg.Wait()
	secs := time.Since(start).Seconds()
	n := total.Load()
	var err error
	if len(errs) > 0 {
		err = errs[0]
	}
	if secs <= 0 || n == 0 {
		return 0, n, err
	}
	return float64(n) * 8 / secs / 1e6, n, err
}

// downloadOnce reads url into nothing, adding the bytes to total as they
// arrive. Running out of time is the normal end, not an error.
func downloadOnce(ctx context.Context, url string, total *atomic.Int64) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
	if err != nil {
		return err
	}
	req.Header.Set("User-Agent", "nover-bench/"+version)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		if ctx.Err() != nil {
			return nil
		}
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("HTTP %d", resp.StatusCode)
	}
	buf := make([]byte, 256<<10)
	for {
		n, err := resp.Body.Read(buf)
		total.Add(int64(n))
		if err != nil {
			if errors.Is(err, io.EOF) || ctx.Err() != nil {
				return nil
			}
			return err
		}
	}
}

// machineInfo returns the CPU model and total / available memory in bytes
// (Linux; empty and zero elsewhere).
func machineInfo() (cpu string, total, avail uint64) {
	cpu = "unknown model"
	if f, err := os.Open("/proc/cpuinfo"); err == nil {
		s := bufio.NewScanner(f)
		for s.Scan() {
			if k, v, ok := strings.Cut(s.Text(), ":"); ok && strings.TrimSpace(k) == "model name" {
				cpu = strings.TrimSpace(v)
				break
			}
		}
		f.Close()
	}
	if f, err := os.Open("/proc/meminfo"); err == nil {
		s := bufio.NewScanner(f)
		for s.Scan() {
			fields := strings.Fields(s.Text())
			if len(fields) < 2 {
				continue
			}
			kb, err := strconv.ParseUint(fields[1], 10, 64)
			if err != nil {
				continue
			}
			switch fields[0] {
			case "MemTotal:":
				total = kb * 1024
			case "MemAvailable:":
				avail = kb * 1024
			}
		}
		f.Close()
	}
	return cpu, total, avail
}

func gigabytes(b uint64) string { return fmt.Sprintf("%.1f GB", float64(b)/1e9) }

func kilobytes(b float64) string { return fmt.Sprintf("%.1f kB", b/1000) }

// group formats n with thousands separators: 1234567 -> "1,234,567".
func group(n int64) string {
	s := strconv.FormatInt(n, 10)
	neg := strings.HasPrefix(s, "-")
	s = strings.TrimPrefix(s, "-")
	var b strings.Builder
	for i, c := range s {
		if i > 0 && (len(s)-i)%3 == 0 {
			b.WriteByte(',')
		}
		b.WriteRune(c)
	}
	if neg {
		return "-" + b.String()
	}
	return b.String()
}
