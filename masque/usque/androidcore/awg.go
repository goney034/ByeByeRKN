package main

import (
	"context"
	"errors"
	"os"
	"strings"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/conn"
	"github.com/amnezia-vpn/amneziawg-go/v3/device"
	"github.com/amnezia-vpn/amneziawg-go/v3/tun"
)

// Used only for the optional in-tunnel Telegram router. Both transports share
// countingDevice and the Android app's existing file descriptor protocol.
type awgTun struct {
	*countingDevice
	mtu    int
	events chan tun.Event
}

func (d *awgTun) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	n, err := d.ReadPacket(bufs[0][offset:])
	if err != nil {
		return 0, err
	}
	sizes[0] = n
	return 1, nil
}
func (d *awgTun) Write(bufs [][]byte, offset int) (int, error) {
	for i, b := range bufs {
		if err := d.WritePacket(b[offset:]); err != nil {
			return i, err
		}
	}
	return len(bufs), nil
}
func (d *awgTun) File() *os.File           { return d.file }
func (d *awgTun) MTU() (int, error)        { return d.mtu, nil }
func (d *awgTun) Name() (string, error)    { return "ByeByeRKN", nil }
func (d *awgTun) Events() <-chan tun.Event { return d.events }
func (d *awgTun) BatchSize() int           { return 1 }
func (d *awgTun) Close() error             { close(d.events); return d.file.Close() }

type protectedBind struct {
	conn.Bind
	app *appConn
}

func (b *protectedBind) Open(port uint16) ([]conn.ReceiveFunc, uint16, error) {
	fns, actual, err := b.Bind.Open(port)
	if err != nil {
		return nil, 0, err
	}
	raw := b.Bind.(conn.PeekLookAtSocketFd)
	for _, get := range []func() (int, error){raw.PeekLookAtSocketFd4, raw.PeekLookAtSocketFd6} {
		fd, e := get()
		if e != nil || b.app.protect(fd) != nil {
			b.Bind.Close()
			return nil, 0, errors.New("protect AWG socket")
		}
	}
	return fns, actual, nil
}
func runAWG(ctx context.Context, app *appConn, packets *countingDevice, config string, mtu int) error {
	nic := &awgTun{packets, mtu, make(chan tun.Event)}
	bind := &protectedBind{conn.NewStdNetBind(), app}
	dev := device.NewDevice(nic, bind, device.NewLogger(device.LogLevelSilent, ""))
	defer dev.Close()
	dev.DisableSomeRoamingForBrokenMobileSemantics()
	if dev.IpcSet(config) != nil {
		return errors.New("AWG configuration rejected")
	}
	if err := dev.Up(); err != nil {
		return err
	}
	tick := time.NewTicker(100 * time.Millisecond)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return nil
		case <-dev.Wait():
			return errors.New("AWG stopped")
		case <-tick.C:
			state, err := dev.IpcGet()
			if err != nil {
				return errors.New("AWG state unavailable")
			}
			for _, line := range strings.Split(state, "\n") {
				if v, ok := strings.CutPrefix(line, "last_handshake_time_sec="); ok && v != "" && v != "0" {
					emit(event{Event: "connected"})
					select {
					case <-ctx.Done():
						return nil
					case <-dev.Wait():
						return errors.New("AWG stopped")
					}
				}
			}
		}
	}
}
