// Package mtproxy handles only Telegram DC TCP streams selected by the user.
// All upstream sockets, including the proxy connection, stay inside WARP.
package mtproxy

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"log"
	"math/rand/v2"
	"net"
	"net/netip"
	"sync"
	"time"

	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/waiter"
)

// Only known DC destinations. MTProxy uses negative DC numbers for media
// (https://core.telegram.org/mtproto/mtproto-transports).
var centers = map[netip.Addr]int16{
	netip.MustParseAddr("149.154.175.51"):        1,
	netip.MustParseAddr("149.154.175.54"):        1,
	netip.MustParseAddr("149.154.175.58"):        1,
	netip.MustParseAddr("149.154.175.52"):        -1,
	netip.MustParseAddr("149.154.167.41"):        2,
	netip.MustParseAddr("149.154.167.151"):       -2,
	netip.MustParseAddr("149.154.167.222"):       -2,
	netip.MustParseAddr("149.154.167.223"):       -2,
	netip.MustParseAddr("149.154.162.123"):       -2,
	netip.MustParseAddr("149.154.175.101"):       3,
	netip.MustParseAddr("149.154.175.102"):       -3,
	netip.MustParseAddr("149.154.164.250"):       -4,
	netip.MustParseAddr("149.154.166.120"):       -4,
	netip.MustParseAddr("149.154.166.121"):       -4,
	netip.MustParseAddr("149.154.167.118"):       -4,
	netip.MustParseAddr("149.154.165.111"):       -4,
	netip.MustParseAddr("91.108.56.100"):         5,
	netip.MustParseAddr("91.108.56.101"):         5,
	netip.MustParseAddr("91.108.56.116"):         5,
	netip.MustParseAddr("91.108.56.126"):         5,
	netip.MustParseAddr("91.108.56.156"):         5,
	netip.MustParseAddr("91.108.56.102"):         -5,
	netip.MustParseAddr("91.108.56.128"):         -5,
	netip.MustParseAddr("91.108.56.151"):         -5,
	netip.MustParseAddr("149.154.175.50"):        1,
	netip.MustParseAddr("149.154.175.53"):        1,
	netip.MustParseAddr("149.154.167.50"):        2,
	netip.MustParseAddr("149.154.167.51"):        2,
	netip.MustParseAddr("149.154.167.220"):       2,
	netip.MustParseAddr("149.154.175.100"):       3,
	netip.MustParseAddr("149.154.167.91"):        4,
	netip.MustParseAddr("149.154.167.92"):        4,
	netip.MustParseAddr("149.154.171.5"):         5,
	netip.MustParseAddr("91.108.56.130"):         5,
	netip.MustParseAddr("2001:b28:f23d:f001::a"): 1,
	netip.MustParseAddr("2001:67c:4e8:f002::a"):  2,
	netip.MustParseAddr("2001:b28:f23d:f003::a"): 3,
	netip.MustParseAddr("2001:67c:4e8:f004::a"):  4,
	netip.MustParseAddr("2001:b28:f23f:f005::a"): 5,
}

type Router struct {
	stack       *stack.Stack
	link        *channel.Endpoint
	ctx         context.Context
	cancel      context.CancelFunc
	direct      sync.Map
	pool        pool
	slots       chan struct{}
	OnConfirmed func(string)
}

func New(parent context.Context, proxies []Proxy, mtu int, output io.Writer) (*Router, error) {
	ctx, cancel := context.WithCancel(parent)
	s := stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol, ipv6.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol},
	})
	r := &Router{stack: s, link: channel.New(256, uint32(mtu), ""), ctx: ctx, cancel: cancel, slots: make(chan struct{}, 64)}
	for _, p := range proxies {
		if p.valid() {
			r.pool.proxies = append(r.pool.proxies, p)
		}
	}
	if len(r.pool.proxies) == 0 {
		r.Close()
		return nil, errors.New("no usable Telegram proxies")
	}
	if s.CreateNIC(1, r.link) != nil || s.SetPromiscuousMode(1, true) != nil || s.SetSpoofing(1, true) != nil {
		r.Close()
		return nil, errors.New("cannot create Telegram interface")
	}
	s.AddRoute(tcpip.Route{Destination: header.IPv4EmptySubnet, NIC: 1})
	s.AddRoute(tcpip.Route{Destination: header.IPv6EmptySubnet, NIC: 1})
	fwd := tcp.NewForwarder(s, 0, 64, r.forward)
	s.SetTransportProtocolHandler(tcp.ProtocolNumber, fwd.HandlePacket)
	go func() {
		for {
			pkt := r.link.ReadContext(ctx)
			if pkt == nil {
				return
			}
			view := pkt.ToView()
			_, err := output.Write(view.AsSlice())
			view.Release()
			pkt.DecRef()
			if err != nil {
				return
			}
		}
	}()
	return r, nil
}

func (r *Router) Start() {
	log.Printf("Telegram MTProxy enabled, %d candidates", len(r.pool.proxies))
	r.pool.start(r.ctx, 2)
}

func (r *Router) Close() { r.cancel(); r.stack.Close(); r.link.Close() }

type flow struct {
	local  uint16
	target netip.AddrPort
}

func destination(packet []byte) (flow, tcpip.NetworkProtocolNumber, int) {
	if len(packet) < 40 {
		return flow{}, 0, 0
	}
	var ip netip.Addr
	var protocol tcpip.NetworkProtocolNumber
	var offset int
	switch packet[0] >> 4 {
	case 4:
		if packet[9] != 6 || binary.BigEndian.Uint16(packet[6:8])&0x3fff != 0 {
			return flow{}, 0, 0
		}
		ip, protocol, offset = netip.AddrFrom4([4]byte(packet[16:20])), header.IPv4ProtocolNumber, int(packet[0]&15)*4
	case 6:
		if packet[6] != 6 {
			return flow{}, 0, 0
		}
		ip, protocol, offset = netip.AddrFrom16([16]byte(packet[24:40])), header.IPv6ProtocolNumber, 40
	default:
		return flow{}, 0, 0
	}
	if centers[ip] == 0 {
		return flow{}, 0, 0
	}
	if offset < 20 || len(packet) < offset+20 {
		return flow{}, 0, 0
	}
	src, port := binary.BigEndian.Uint16(packet[offset:]), binary.BigEndian.Uint16(packet[offset+2:])
	if port != 443 && port != 80 && port != 5222 && port != 4927 {
		return flow{}, 0, 0
	}
	return flow{src, netip.AddrPortFrom(ip, port)}, protocol, offset
}

// Hold only new connections, never unrelated traffic or established streams.
func IsOpening(packet []byte) bool {
	_, _, offset := destination(packet)
	return offset != 0 && packet[offset+13]&0x17 == 2
}

func (r *Router) Handle(packet []byte) bool {
	f, protocol, offset := destination(packet)
	if offset == 0 {
		return false
	}
	if _, ok := r.direct.Load(f); ok {
		return false
	}
	// The tunnel reuses its read buffer as soon as Handle returns.
	p := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData(append([]byte(nil), packet...))})
	r.link.InjectInbound(protocol, p)
	p.DecRef()
	return true
}

func (r *Router) forward(req *tcp.ForwarderRequest) {
	select {
	case r.slots <- struct{}{}:
		defer func() { <-r.slots }()
	default:
		req.Complete(true)
		return
	}
	id := req.ID()
	ip, _ := netip.AddrFromSlice(id.LocalAddress.AsSlice())
	dc := centers[ip]
	if dc == 0 {
		req.Complete(true)
		return
	}
	var q waiter.Queue
	ep, tcpErr := req.CreateEndpoint(&q)
	req.Complete(tcpErr != nil)
	if tcpErr != nil {
		return
	}
	client := gonet.NewTCPConn(&q, ep)
	defer client.Close()
	stop := context.AfterFunc(r.ctx, func() { client.Close() })
	defer stop()
	client.SetDeadline(time.Now().Add(12 * time.Second))
	prefix, mode, in, out, err := readClient(client)
	if err != nil {
		if r.ctx.Err() == nil {
			log.Printf("Telegram MTProxy client closed before header DC%d", dc)
		}
		return
	}
	if mode != 0 {
		log.Printf("Telegram MTProxy client stream DC%d", dc)
		client.SetDeadline(time.Time{})
		upstream, tx, rx, selected := r.pool.open(r.ctx, dc, mode)
		if upstream != nil {
			defer upstream.Close()
			stopUpstream := context.AfterFunc(r.ctx, func() { upstream.Close() })
			defer stopUpstream()
			relay(client, upstream, in, out, tx, rx, r.pool.replyTimeout(selected), func(delivered int) {
				if delivered > 0 {
					log.Printf("Telegram MTProxy delivered >=%d bytes DC%d", delivered, dc)
					if r.pool.confirm(selected, delivered >= 4096) && r.OnConfirmed != nil {
						r.OnConfirmed(selected.Endpoint)
					}
				} else if r.ctx.Err() == nil {
					r.pool.reject(r.ctx, selected, dc)
				}
			})
			return
		}
		if r.pool.pending() {
			// Don't pin a client to a blocked direct route while another candidate is being verified.
			log.Printf("Telegram MTProxy selection pending, retry stream DC%d", dc)
			return
		}
		log.Printf("Telegram MTProxy no candidate DC%d, using WARP", dc)
	} else {
		log.Printf("Telegram MTProxy unsupported transport DC%d, using WARP", dc)
	}
	// Unsupported transports or unavailable proxies continue to their original DC.
	r.passthrough(client, netip.AddrPortFrom(ip, id.LocalPort), prefix)
}

func (r *Router) passthrough(client net.Conn, target netip.AddrPort, prefix []byte) {
	// Reserve a source port before dialing so our own SYN passes to WARP exactly once.
	for i := 0; i < 4; i++ {
		f := flow{uint16(32768 + rand.IntN(28000)), target}
		if _, ok := r.direct.LoadOrStore(f, true); ok {
			continue
		}
		d := net.Dialer{LocalAddr: &net.TCPAddr{Port: int(f.local)}, Timeout: 4 * time.Second}
		conn, err := d.DialContext(r.ctx, "tcp", target.String())
		if err != nil {
			r.direct.Delete(f)
			var op *net.OpError
			if errors.As(err, &op) && op.Timeout() {
				return
			}
			continue
		}
		defer func() { time.AfterFunc(30*time.Second, func() { r.direct.Delete(f) }) }()
		defer conn.Close()
		client.SetDeadline(time.Time{})
		if _, err := conn.Write(prefix); err != nil {
			return
		}
		relay(client, conn, nil, nil, nil, nil, 0, nil)
		return
	}
}
