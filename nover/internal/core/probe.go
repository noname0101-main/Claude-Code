package core

import (
	"context"
	"crypto/rand"
	"encoding/binary"
	"errors"
	"net"
	"net/netip"
	"time"
)

// ProbeRTT measures the round-trip time to a NOVER server with a single
// handshake on a temporary UDP socket: it sends an initiation, waits for the
// server's response and authenticates it. The resulting session keys are
// discarded at once. priv must belong to a peer registered on the server;
// servers never answer unknown keys, so the probe then times out.
//
// Do not probe the server a running device is connected to: the server
// keeps only one pending handshake per peer.
func ProbeRTT(ctx context.Context, priv PrivateKey, server PublicKey, ep netip.AddrPort) (time.Duration, error) {
	if _, ok := ctx.Deadline(); !ok {
		var cancel context.CancelFunc
		ctx, cancel = context.WithTimeout(ctx, 3*time.Second)
		defer cancel()
	}
	network := "udp4"
	if ep.Addr().Is6() && !ep.Addr().Is4In6() {
		network = "udp6"
	}
	conn, err := net.ListenUDP(network, nil)
	if err != nil {
		return 0, err
	}
	defer conn.Close()
	stop := context.AfterFunc(ctx, func() { conn.SetReadDeadline(time.Unix(1, 0)) })
	defer stop()

	pub := priv.PublicKey()
	var ss [KeySize]byte
	defer clear(ss[:])
	if err := dh(&ss, (*[KeySize]byte)(&priv), server[:]); err != nil {
		return 0, err
	}
	preHash := preMessageHash(server)
	mac1Own := hashConcat(labelMAC1, pub[:])
	cookies := newCookieGenerator(server)
	defer cookies.wipe()
	mask := newMasker(server)
	defer clear(mask.key[:])
	var idxb [4]byte
	if _, err := rand.Read(idxb[:]); err != nil {
		return 0, err
	}
	idx := binary.LittleEndian.Uint32(idxb[:])
	dst := net.UDPAddrFromAddrPort(ep)

	for attempt := 0; attempt < 2; attempt++ { // a second try only after a cookie reply
		st := new(initiatorState)
		total := initMinSize + randIntn(maxHandshakePad+1)
		var out [maxHandshakeSize]byte
		ts := timestamp(time.Now())
		if err := createInitiation(st, out[headerSize:headerSize+noiseInitLen], pub, server, &ss, &preHash, &ts); err != nil {
			st.wipe()
			return 0, err
		}
		putHeader(out[:], msgInit, idx)
		_, _ = rand.Read(out[headerSize+noiseInitLen : total-2*macSize])
		cookies.addMACs(out[:total], time.Now())
		mask.mask(out[:total])
		sent := preciseNanos()
		if _, err := conn.WriteToUDP(out[:total], dst); err != nil {
			st.wipe()
			return 0, err
		}
		rtt, cookie, err := awaitResponse(conn, st, &priv, &mac1Own, &mask, cookies, idx, sent)
		st.wipe()
		if err != nil {
			if ctx.Err() != nil {
				return 0, errors.New("probe: no answer (timeout)")
			}
			return 0, err
		}
		if !cookie {
			return rtt, nil
		}
	}
	return 0, errors.New("probe: server under load")
}

// awaitResponse reads until an authenticated response or a cookie reply
// for idx arrives; anything else is ignored.
func awaitResponse(conn *net.UDPConn, st *initiatorState, priv *PrivateKey, mac1Own *[hashSize]byte,
	mask *masker, cookies *cookieGenerator, idx uint32, sent int64) (time.Duration, bool, error) {
	buf := make([]byte, 2048)
	for {
		n, _, err := conn.ReadFromUDP(buf)
		if err != nil {
			return 0, false, err
		}
		got := preciseNanos()
		pkt := buf[:n]
		switch mask.unmask(pkt) {
		case msgResponse:
			if len(pkt) < respMinSize || headerIndex(pkt) != idx || !checkMAC1(mac1Own, pkt, macSize) {
				continue
			}
			send, recv, err := consumeResponse(st, pkt[headerSize:headerSize+noiseRespLen], priv)
			clear(send[:])
			clear(recv[:])
			if err != nil {
				continue
			}
			return time.Duration(got - sent), false, nil
		case msgCookie:
			if headerIndex(pkt) == idx && cookies.consumeReply(pkt, time.Now()) {
				return 0, true, nil
			}
		}
	}
}
