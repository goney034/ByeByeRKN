package mtproxy

import (
	"bytes"
	"context"
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"io"
	"net"
	"net/netip"
	"sync"
	"testing"
	"time"

	"golang.zx2c4.com/wireguard/tun/netstack"
)

type testWriter func([]byte) (int, error)

func (f testWriter) Write(b []byte) (int, error) { return f(b) }

const testSecret = "0123456789abcdef0123456789abcdef"

func TestIsolatedTelegramFlow(t *testing.T) {
	t.Run("IPv4", func(t *testing.T) { isolatedFlow(t, "tcp4", "172.16.0.2", "149.154.167.51:443", 2) })
	t.Run("IPv6", func(t *testing.T) { isolatedFlow(t, "tcp6", "fd00::2", "[2001:67c:4e8:f002::a]:443", 2) })
	t.Run("ExtraDC2", func(t *testing.T) { isolatedFlow(t, "tcp4", "172.16.0.2", "149.154.167.41:443", 2) })
	t.Run("Media", func(t *testing.T) { isolatedFlow(t, "tcp4", "172.16.0.2", "149.154.167.222:443", -2) })
}

func isolatedFlow(t *testing.T, network, local, target string, dc int16) {
	ctx, cancel := context.WithTimeout(context.Background(), 8*time.Second)
	defer cancel()
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	dev, client, err := netstack.CreateNetTUN([]netip.Addr{netip.MustParseAddr(local)}, nil, 1280)
	if err != nil {
		t.Fatal(err)
	}
	defer dev.Close()
	out := testWriter(func(b []byte) (int, error) {
		_, err := dev.Write([][]byte{bytes.Clone(b)}, 0)
		return len(b), err
	})
	r, err := New(ctx, []Proxy{{"192.0.2.1:443", testSecret}}, 1280, out)
	if err != nil {
		t.Fatal(err)
	}
	defer r.Close()
	saved := make(chan string, 1)
	r.OnConfirmed = func(endpoint string) { saved <- endpoint }
	r.pool.proxies = []Proxy{{listener.Addr().String(), testSecret}}
	go func() {
		buf := make([]byte, 2048)
		sizes := make([]int, 1)
		for {
			_, err := dev.Read([][]byte{buf}, sizes, 0)
			if err != nil {
				return
			}
			if !r.Handle(buf[:sizes[0]]) {
				return
			}
		}
	}()
	result := make(chan error, 1)
	go func() {
		for i := 0; i < 2; i++ {
			c, err := listener.Accept()
			if err != nil {
				result <- err
				return
			}
			err = respond(c, i == 0, dc)
			c.Close()
			if err != nil {
				result <- err
				return
			}
		}
		result <- nil
	}()
	// This TCP connection exists exclusively in the in-memory stack.
	c, err := client.DialContext(ctx, network, target)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	c.SetDeadline(time.Now().Add(5 * time.Second))
	tx, rx, err := begin(c, 0, abridged, nil)
	if err != nil {
		t.Fatal(err)
	}
	msg := []byte("hello")
	tx.XORKeyStream(msg, msg)
	if _, err = c.Write(msg); err != nil {
		t.Fatal(err)
	}
	msg = make([]byte, 4096)
	if _, err = io.ReadFull(c, msg); err != nil {
		t.Fatal(err)
	}
	rx.XORKeyStream(msg, msg)
	if !bytes.Equal(msg, bytes.Repeat([]byte{0x63}, 4096)) {
		t.Fatal("bad response")
	}
	select {
	case endpoint := <-saved:
		if endpoint != listener.Addr().String() {
			t.Fatal("wrong proxy saved")
		}
	case <-ctx.Done():
		t.Fatal("missing confirmation")
	}
	if err = <-result; err != nil {
		t.Fatal(err)
	}
}

func respond(c net.Conn, probe bool, dc int16) error {
	c.SetDeadline(time.Now().Add(3 * time.Second))
	header := make([]byte, 64)
	if _, err := io.ReadFull(c, header); err != nil {
		return err
	}
	secret, _ := hex.DecodeString(testSecret)
	rx, tx := streams(header, secret)
	rx.XORKeyStream(header, header)
	if probe {
		dc = 2
	}
	if binary.LittleEndian.Uint32(header[56:]) != abridged || int16(binary.LittleEndian.Uint16(header[60:])) != dc {
		return fmt.Errorf("wrong transport or DC")
	}
	n := 5
	if probe {
		n = 41
	}
	b := make([]byte, n)
	if _, err := io.ReadFull(c, b); err != nil {
		return err
	}
	rx.XORKeyStream(b, b)
	if probe {
		if binary.LittleEndian.Uint32(b[21:]) != 0xbe7e8ef1 {
			return fmt.Errorf("expected req_pq_multi")
		}
		binary.LittleEndian.PutUint32(b[21:], 0x05162463)
	} else {
		if string(b) != "hello" {
			return fmt.Errorf("wrong request")
		}
		b = bytes.Repeat([]byte{0x63}, 4096)
	}
	tx.XORKeyStream(b, b)
	_, err := c.Write(b)
	return err
}

func TestSharedSearchBeyondFirstThree(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	release := make(chan struct{})
	var mu sync.Mutex
	seen := map[string]bool{}
	p := pool{probe: func(ctx context.Context, candidate Proxy, dc int16) bool {
		select {
		case <-release:
		case <-ctx.Done():
			return false
		}
		mu.Lock()
		defer mu.Unlock()
		if seen[candidate.Endpoint] {
			t.Error("duplicate candidate")
		}
		seen[candidate.Endpoint] = true
		return candidate.Endpoint == "7"
	}}
	for i := 0; i < 8; i++ {
		p.proxies = append(p.proxies, Proxy{Endpoint: fmt.Sprint(i)})
	}
	done := p.start(ctx, 2)
	if done != p.start(ctx, 4) {
		t.Fatal("parallel searches")
	}
	close(release)
	select {
	case <-done:
	case <-ctx.Done():
		t.Fatal("search timed out")
	}
	if p.current != &p.proxies[7] {
		t.Fatal("last candidate not selected")
	}
}

func TestExhaustionAndCooldown(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	var mu sync.Mutex
	seen := map[string]int{}
	p := pool{probe: func(_ context.Context, c Proxy, _ int16) bool {
		mu.Lock()
		defer mu.Unlock()
		seen[c.Endpoint]++
		return false
	}}
	for i := 0; i < 9; i++ {
		p.proxies = append(p.proxies, Proxy{Endpoint: fmt.Sprint(i)})
	}
	select {
	case <-p.start(ctx, 2):
	case <-ctx.Done():
		t.Fatal("search timed out")
	}
	for _, c := range p.proxies {
		if seen[c.Endpoint] != 1 {
			t.Fatal("missing or duplicate probe")
		}
	}
	if p.start(ctx, 2) != nil || p.current != nil {
		t.Fatal("no cooldown")
	}
}

func TestFailedDialSwitchesProxyForSameClient(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer listener.Close()
	p := pool{
		proxies: []Proxy{{"invalid", testSecret}, {listener.Addr().String(), testSecret}},
		probe:   func(_ context.Context, c Proxy, _ int16) bool { return c.Endpoint == listener.Addr().String() },
		next:    1,
	}
	p.current = &p.proxies[0]
	conn, _, _, selected := p.open(ctx, 4, abridged)
	if conn == nil {
		t.Fatal("failed to retry client dial")
	}
	defer conn.Close()
	if selected != &p.proxies[1] {
		t.Fatal("unexpected proxy")
	}
}

func TestStandbyAndConcurrentReplies(t *testing.T) {
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	p := pool{proxies: make([]Proxy, 6), probe: func(context.Context, Proxy, int16) bool { return true }}
	select {
	case <-p.start(ctx, 2):
	case <-ctx.Done():
		t.Fatal("no winner")
	}
	var first, second *Proxy
	for second == nil {
		p.mu.Lock()
		first, second = p.current, p.standby
		p.mu.Unlock()
		if ctx.Err() != nil {
			t.Fatal("no standby")
		}
		time.Sleep(time.Millisecond)
	}
	if first == second || p.replyTimeout(first) != 4*time.Second {
		t.Fatal("initial selection")
	}
	if p.confirm(first, false) {
		t.Fatal("short response promoted")
	}
	if !p.confirm(first, true) || p.replyTimeout(first) != 10*time.Second {
		t.Fatal("missing confirmation")
	}
	p.reject(ctx, first, 2)
	if p.current != first {
		t.Fatal("single failed stream displaced working proxy")
	}
	p.reject(ctx, first, 2)
	if p.current != second || p.replyTimeout(second) != 4*time.Second {
		t.Fatal("standby not promoted")
	}
	if p.confirm(first, true) {
		t.Fatal("late old response changed current proxy")
	}
}

func TestCancelSearch(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	p := pool{proxies: make([]Proxy, 6), probe: func(ctx context.Context, _ Proxy, _ int16) bool { <-ctx.Done(); return false }}
	done := p.start(ctx, 2)
	cancel()
	select {
	case <-done:
	case <-time.After(time.Second):
		t.Fatal("shutdown blocked")
	}
	if p.current != nil {
		t.Fatal("selected proxy after cancellation")
	}
}

func TestOnlyTelegramOpeningsWaitForExit(t *testing.T) {
	pkt := make([]byte, 40)
	pkt[0], pkt[9], pkt[33] = 0x45, 6, 2
	copy(pkt[16:], []byte{149, 154, 167, 51})
	binary.BigEndian.PutUint16(pkt[22:], 443)
	if !IsOpening(pkt) {
		t.Fatal("missed initial SYN")
	}
	for _, flags := range []byte{0x10, 0x12, 0x04, 0x01, 0x18} {
		pkt[33] = flags
		if IsOpening(pkt) {
			t.Fatal("established or closing connection delayed")
		}
	}
	pkt[33] = 2
	pkt[19] = 37
	if IsOpening(pkt) {
		t.Fatal("other host delayed")
	}
	if IsOpening(pkt[:18]) {
		t.Fatal("short packet")
	}
}

func TestOnlyTelegramDCConnectionsAreRouted(t *testing.T) {
	r := &Router{}
	pkt := make([]byte, 40)
	pkt[0] = 0x45
	copy(pkt[16:], []byte{149, 154, 167, 51})
	binary.BigEndian.PutUint16(pkt[22:], 443)
	pkt[9] = 17
	if r.Handle(pkt) {
		t.Fatal("UDP intercepted")
	}
	pkt[9] = 6
	pkt[19] = 37
	if r.Handle(pkt) {
		t.Fatal("unknown target intercepted")
	}
	pkt[19] = 51
	binary.BigEndian.PutUint16(pkt[22:], 8080)
	if r.Handle(pkt) {
		t.Fatal("unrelated port intercepted")
	}
	if (Proxy{"127.0.0.1:80", testSecret}).valid() || (Proxy{"149.154.167.51:443", testSecret}).valid() {
		t.Fatal("recursive or local destination accepted")
	}
}
