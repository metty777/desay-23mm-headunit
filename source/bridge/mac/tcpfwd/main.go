// tcpfwd: 跑在网关手机上的 TCP 端口转发器。
// 用途：Mac 不在手机热点 Wi-Fi 时，把「Mac → adb forward → 手机 127.0.0.1」的连接转到车机。
// 这样 Mac 上的 adb pair / adb connect 走的是：
//   Mac adb ──USB──▶ 手机 adbd(forward) ──▶ 手机 127.0.0.1:L ──tcpfwd──▶ 车机 HOST:R
// TLS 是端到端的（Mac adb ↔ 车机 adbd），手机只搬字节。
//
// 用法: tcpfwd <listen_port>:<target_host>:<target_port> [<listen_port>:<host>:<port> ...]
package main

import (
	"fmt"
	"io"
	"net"
	"os"
	"strconv"
	"strings"
)

func pipe(a, b net.Conn) {
	done := make(chan struct{}, 2)
	cp := func(dst, src net.Conn) {
		io.Copy(dst, src)
		// 半关闭：让对端读到 EOF（TLS 握手与 adb 协议都依赖这个）
		if tc, ok := dst.(*net.TCPConn); ok {
			tc.CloseWrite()
		}
		done <- struct{}{}
	}
	go cp(b, a)
	go cp(a, b)
	<-done
	<-done
	a.Close()
	b.Close()
}

func serve(lp int, target string) {
	ln, err := net.Listen("tcp", "127.0.0.1:"+strconv.Itoa(lp))
	if err != nil {
		fmt.Fprintln(os.Stderr, "tcpfwd: listen", lp, err)
		os.Exit(1)
	}
	fmt.Fprintf(os.Stderr, "tcpfwd: 127.0.0.1:%d -> %s\n", lp, target)
	for {
		c, err := ln.Accept()
		if err != nil {
			continue
		}
		go func(c net.Conn) {
			t, err := net.Dial("tcp", target)
			if err != nil {
				c.Close()
				return
			}
			pipe(c, t)
		}(c)
	}
}

func main() {
	if len(os.Args) < 2 {
		fmt.Fprintln(os.Stderr, "usage: tcpfwd <listen_port>:<target_host>:<target_port> [more...]")
		os.Exit(2)
	}
	for _, a := range os.Args[1:] {
		p := strings.SplitN(a, ":", 3)
		if len(p) != 3 {
			fmt.Fprintln(os.Stderr, "tcpfwd: bad arg", a)
			os.Exit(2)
		}
		lp, err := strconv.Atoi(p[0])
		if err != nil {
			fmt.Fprintln(os.Stderr, "tcpfwd: bad port", p[0])
			os.Exit(2)
		}
		go serve(lp, net.JoinHostPort(p[1], p[2]))
	}
	select {}
}
