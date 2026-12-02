//go:build linux

package main

import (
	"net"
	"syscall"
)

func originalDst(c net.Conn) (string, int) {
	tc, ok := c.(*net.TCPConn)
	if !ok {
		return "", 0
	}
	f, err := tc.File()
	if err != nil {
		return "", 0
	}
	defer f.Close()
	m, err := syscall.GetsockoptIPv6Mreq(int(f.Fd()), syscall.SOL_IP, 80)
	if err != nil {
		return "", 0
	}
	b := m.Multiaddr
	return net.IPv4(b[4], b[5], b[6], b[7]).String(), int(b[2])<<8 | int(b[3])
}
