package mtproxy

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/sha256"
	"encoding/binary"
	"encoding/hex"
	"io"
	"log"
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"time"
)

// Only the outer transport framing is translated. Telegram retains its own
// session keys and MTProto payload encryption end to end with its DC.
const (
	abridged     uint32 = 0xefefefef
	intermediate uint32 = 0xeeeeeeee
	padded       uint32 = 0xdddddddd
)

type Proxy struct {
	Endpoint string
	Secret   string
}

func (p Proxy) valid() bool {
	target, err := netip.ParseAddrPort(p.Endpoint)
	if err != nil || target.Port() == 0 {
		return false
	}
	ip := target.Addr()
	if !ip.Is4() || !ip.IsGlobalUnicast() || ip.IsPrivate() || centers[ip] != 0 {
		return false
	}
	raw := ip.As4()
	if raw[0] == 0 || raw[0] >= 224 || raw[0] == 100 && raw[1]&192 == 64 {
		return false
	}
	key, err := hex.DecodeString(p.Secret)
	return err == nil && len(key) == 16
}

func stream(seed, secret []byte) cipher.Stream {
	key := seed[:32]
	if len(secret) > 0 {
		digest := sha256.Sum256(append(key[:32:32], secret...))
		key = digest[:]
	}
	block, _ := aes.NewCipher(key)
	return cipher.NewCTR(block, seed[32:48])
}

func streams(header, secret []byte) (cipher.Stream, cipher.Stream) {
	var reverse [48]byte
	for i := range reverse {
		reverse[i] = header[55-i]
	}
	return stream(header[8:56], secret), stream(reverse[:], secret)
}

// Telegram can start with an explicit transport identifier or an obfuscated
// header. Save the original prefix until we have a working upstream.
func readClient(src io.Reader) (prefix []byte, mode uint32, incoming, outgoing cipher.Stream, err error) {
	buf := make([]byte, 64)
	if _, err = io.ReadFull(src, buf[:1]); err != nil {
		return
	}
	if buf[0] == 0xef {
		return buf[:1], abridged, nil, nil, nil
	}
	if _, err = io.ReadFull(src, buf[1:4]); err != nil {
		return
	}
	tag := binary.LittleEndian.Uint32(buf)
	if tag == intermediate || tag == padded {
		return buf[:4], tag, nil, nil, nil
	}
	if _, err = io.ReadFull(src, buf[4:]); err != nil {
		return
	}
	incoming, outgoing = streams(buf, nil)
	var decoded [64]byte
	incoming.XORKeyStream(decoded[:], buf)
	tag = binary.LittleEndian.Uint32(decoded[56:])
	if tag != abridged && tag != intermediate && tag != padded {
		return buf, 0, nil, nil, nil
	}
	return buf, tag, incoming, outgoing, nil
}

func begin(dst io.Writer, dc int16, mode uint32, secret []byte) (cipher.Stream, cipher.Stream, error) {
	var header [64]byte
	for {
		rand.Read(header[:])
		if header[0] == 0xef || binary.LittleEndian.Uint32(header[4:8]) == 0 {
			continue
		}
		switch string(header[:4]) {
		case "HEAD", "POST", "GET ", "OPTI", "\xdd\xdd\xdd\xdd", "\xee\xee\xee\xee", "\x16\x03\x01\x02":
			continue
		}
		break
	}
	binary.LittleEndian.PutUint32(header[56:], mode)
	binary.LittleEndian.PutUint16(header[60:], uint16(dc))
	tx, rx := streams(header[:], secret)
	var encoded [64]byte
	tx.XORKeyStream(encoded[:], header[:])
	copy(header[56:], encoded[56:])
	_, err := dst.Write(header[:])
	return tx, rx, err
}

func relay(client, remote net.Conn, in, out, tx, rx cipher.Stream, timeout time.Duration, feedback func(int)) {
	var clientDone atomic.Bool
	pump := func(dst, src net.Conn, decode, encode cipher.Stream) {
		var input io.Reader = src
		if decode != nil {
			input = cipher.StreamReader{S: decode, R: input}
		}
		if encode != nil {
			input = cipher.StreamReader{S: encode, R: input}
		}
		if feedback != nil && src == remote {
			remote.SetReadDeadline(time.Now().Add(timeout))
			// Copy as data arrives, including any quick ACK. A short error or an
			// ACK alone isn't evidence that the proxy can carry MTProto data.
			n, err := io.CopyN(dst, input, 64)
			remote.SetReadDeadline(time.Time{})
			if n == 64 {
				feedback(64)
			} else {
				if !clientDone.Load() && err != nil {
					feedback(0)
				}
				dst.Close()
				src.Close()
				return
			}
			// A keepalive alone must not promote a proxy for the next tunnel.
			// Forward partial reads immediately, even for long-lived idle clients.
			if _, err := io.CopyN(dst, input, 4096-64); err == nil {
				feedback(4096)
			} else {
				dst.Close()
				src.Close()
				return
			}
		}
		io.Copy(dst, input)
		if src == client {
			clientDone.Store(true)
		}
		dst.Close()
		src.Close()
	}
	done := make(chan struct{})
	go func() { defer close(done); pump(remote, client, in, tx) }()
	pump(client, remote, rx, out)
	<-done
}

type pool struct {
	proxies     []Proxy
	mu          sync.Mutex
	current     *Proxy
	retryAt     time.Time
	next        int
	searching   chan struct{}
	probe       func(context.Context, Proxy, int16) bool
	rejected    *Proxy
	standby     *Proxy
	stopReserve context.CancelFunc
	lastReply   time.Time
	failures    int
	promoted    bool
}

func dial(ctx context.Context, p Proxy, dc int16, mode uint32) (net.Conn, cipher.Stream, cipher.Stream) {
	d := net.Dialer{Timeout: 1800 * time.Millisecond}
	conn, err := d.DialContext(ctx, "tcp4", p.Endpoint)
	if err != nil {
		return nil, nil, nil
	}
	conn.SetDeadline(time.Now().Add(2 * time.Second))
	key, _ := hex.DecodeString(p.Secret)
	tx, rx, err := begin(conn, dc, mode, key)
	if err != nil {
		conn.Close()
		return nil, nil, nil
	}
	return conn, tx, rx
}

// Require a Telegram resPQ with our nonce, not just an open TCP port.
func check(ctx context.Context, p Proxy, dc int16) bool {
	conn, tx, rx := dial(ctx, p, dc, abridged)
	if conn == nil {
		return false
	}
	defer conn.Close()
	stop := context.AfterFunc(ctx, func() { conn.Close() })
	defer stop()
	var request [41]byte
	request[0] = 10
	now := time.Now()
	id := uint64(now.Unix())<<32 | uint64(now.Nanosecond())*4
	binary.LittleEndian.PutUint64(request[9:], id)
	binary.LittleEndian.PutUint32(request[17:], 20)
	binary.LittleEndian.PutUint32(request[21:], 0xbe7e8ef1)
	var nonce [16]byte
	rand.Read(nonce[:])
	copy(request[25:], nonce[:])
	tx.XORKeyStream(request[:], request[:])
	if _, err := conn.Write(request[:]); err != nil {
		return false
	}
	var response [41]byte
	if _, err := io.ReadFull(cipher.StreamReader{S: rx, R: conn}, response[:]); err != nil {
		return false
	}
	return response[0] >= 10 && response[0] < 127 && binary.LittleEndian.Uint64(response[1:]) == 0 &&
		binary.LittleEndian.Uint32(response[21:]) == 0x05162463 && [16]byte(response[25:]) == nonce
}

// A single search belongs to the tunnel, not to the first Telegram connection.
// Short-lived clients may time out without losing progress through the list.
func (p *pool) start(ctx context.Context, dc int16) <-chan struct{} {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.searching != nil {
		return p.searching
	}
	if ctx.Err() != nil || p.current != nil || len(p.proxies) == 0 || time.Now().Before(p.retryAt) {
		return nil
	}
	done := make(chan struct{})
	p.searching = done
	// The initial resPQ probe always uses a main DC, including for media streams.
	if dc < 0 {
		dc = -dc
	}
	go p.search(ctx, dc, p.next, done, p.rejected)
	p.rejected = nil
	return done
}

func (p *pool) pending() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.searching != nil || p.current != nil
}

func (p *pool) search(parent context.Context, dc int16, start int, done chan struct{}, rejected *Proxy) {
	ctx, cancel := context.WithCancel(parent)
	var selected *Proxy
	defer func() {
		cancel()
		if selected != nil {
			return
		}
		p.mu.Lock()
		defer p.mu.Unlock()
		p.searching = nil
		defer close(done)
		if parent.Err() != nil {
			return
		}
		p.retryAt = time.Now().Add(30 * time.Second)
		log.Printf("Telegram MTProxy exhausted %d candidates DC%d, using WARP", len(p.proxies), dc)
	}()
	const width = 3
	results := make(chan int, width)
	probe := p.probe
	if probe == nil {
		probe = check
	}
	launched, finished := 0, 0
	limit := len(p.proxies)
	for finished < limit {
		for launched < limit && launched-finished < width && ctx.Err() == nil {
			index := (start + launched) % len(p.proxies)
			launched++
			go func() {
				if &p.proxies[index] != rejected && probe(ctx, p.proxies[index], dc) {
					results <- index
				} else {
					results <- -1
				}
			}()
		}
		select {
		case <-ctx.Done():
			return
		case i := <-results:
			finished++
			if i >= 0 {
				p.mu.Lock()
				if ctx.Err() != nil {
					p.mu.Unlock()
					return
				}
				if selected != nil {
					if p.current == selected {
						p.standby = &p.proxies[i]
						log.Printf("Telegram MTProxy standby ready DC%d", dc)
					}
					p.mu.Unlock()
					return
				}
				selected = &p.proxies[i]
				p.current, p.next = selected, (i+1)%len(p.proxies)
				p.searching = nil
				p.stopReserve = cancel
				close(done)
				p.mu.Unlock()
				log.Printf("Telegram MTProxy verified DC%d, %d failed, %d/%d started", dc, finished-1, launched, len(p.proxies))
				// Release clients immediately. Reuse outstanding probes and at most
				// one extra batch to find a fallback before the first real reply.
				limit = min(limit, launched+width)
				continue
			}
			if selected == nil && finished%width == 0 && finished < len(p.proxies) {
				log.Printf("Telegram MTProxy failed %d/%d DC%d, continuing", finished, len(p.proxies), dc)
			}
		}
	}
}

func (p *pool) replyTimeout(selected *Proxy) time.Duration {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.current == selected && !p.lastReply.IsZero() {
		return 10 * time.Second
	}
	return 4 * time.Second
}

func (p *pool) confirm(selected *Proxy, substantial bool) bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.current != selected {
		return false
	}
	p.lastReply = time.Now()
	p.failures = 0
	if !substantial || p.promoted {
		return false
	}
	p.promoted = true
	if p.stopReserve != nil {
		p.stopReserve()
		p.stopReserve = nil
	}
	return true
}

func (p *pool) reject(ctx context.Context, selected *Proxy, dc int16) {
	p.mu.Lock()
	if p.current != selected {
		p.mu.Unlock()
		return
	}
	p.failures++
	if time.Since(p.lastReply) < 30*time.Second && p.failures < 2 {
		p.mu.Unlock()
		return
	}
	if p.stopReserve != nil {
		p.stopReserve()
		p.stopReserve = nil
	}
	p.lastReply = time.Time{}
	p.failures = 0
	p.promoted = false
	p.current, p.standby = p.standby, nil
	p.rejected = selected
	if p.current != nil {
		p.mu.Unlock()
		log.Printf("Telegram MTProxy switched to standby DC%d", dc)
		return
	}
	p.mu.Unlock()
	log.Printf("Telegram MTProxy lost DC%d, selecting next", dc)
	p.start(ctx, dc)
}

func (p *pool) open(ctx context.Context, dc int16, mode uint32) (net.Conn, cipher.Stream, cipher.Stream, *Proxy) {
	// The previous 7s budget expired before a busy 30-entry pool could be checked.
	wait, cancel := context.WithTimeout(ctx, 22*time.Second)
	defer cancel()
	for attempt := 0; attempt < 2; attempt++ {
		if done := p.start(ctx, dc); done != nil {
			select {
			case <-done:
			case <-wait.Done():
				return nil, nil, nil, nil
			}
		}
		p.mu.Lock()
		selected := p.current
		p.mu.Unlock()
		if selected == nil || wait.Err() != nil {
			break
		}
		conn, tx, rx := dial(wait, *selected, dc, mode)
		if conn != nil {
			conn.SetDeadline(time.Time{})
			return conn, tx, rx, selected
		}
		if wait.Err() != nil {
			break
		}
		p.reject(ctx, selected, dc)
	}
	return nil, nil, nil, nil
}
