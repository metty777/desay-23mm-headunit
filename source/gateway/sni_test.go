package main

import (
	"bufio"
	"bytes"
	"crypto/tls"
	"encoding/binary"
	"net"
	"testing"
	"time"
)

// 用真实 tls 客户端生成一个 ClientHello，验证 peekClientHello 能不消费数据地取出 SNI
func TestPeekClientHelloSNI(t *testing.T) {
	cl, sv := net.Pipe()
	go func() {
		c := tls.Client(cl, &tls.Config{ServerName: "Dldir1.QQ.com", InsecureSkipVerify: true})
		c.Handshake()
	}()
	sv.SetReadDeadline(time.Now().Add(3 * time.Second))
	br := bufio.NewReader(sv)
	sni, ok := peekClientHello(br)
	if !ok {
		t.Fatalf("应识别为 TLS")
	}
	if sni != "dldir1.qq.com" {
		t.Fatalf("SNI = %q", sni)
	}
	// 数据未被消费：首个字节仍是 TLS handshake 记录
	if b, _ := br.Peek(5); len(b) != 5 || b[0] != 0x16 {
		t.Fatalf("peek 消费了数据: %x", b)
	}
	sv.Close()
	cl.Close()
}

func TestPeekClientHelloNonTLS(t *testing.T) {
	br := bufio.NewReader(bytes.NewReader([]byte{0x10, 0x10, 0x00, 0x04, 'M', 'Q', 'T', 'T'}))
	if _, ok := peekClientHello(br); ok {
		t.Fatalf("MQTT CONNECT 不应识别为 TLS")
	}
}

func TestBypassTTL(t *testing.T) {
	bypassUntil, bypassHits = map[string]time.Time{}, map[string]int{}
	if isBypassed("a.b.c") {
		t.Fatal("未记录不应透传")
	}
	markBypassed("a.b.c")
	if !isBypassed("a.b.c") {
		t.Fatal("记录后应透传")
	}
	bypassUntil["a.b.c"] = time.Now().Add(-time.Second)
	if isBypassed("a.b.c") {
		t.Fatal("过期后不应透传")
	}
	if isBypassed("") {
		t.Fatal("空 key 不应透传")
	}
}

func TestIsCertRejection(t *testing.T) {
	cases := map[string]bool{
		"remote error: tls: unknown certificate":                       true,
		"tls: no cipher suite supported by both client and server":     true,
		"tls: first record does not look like a TLS handshake":         true,
		"read tcp 1.2.3.4:8443->1.2.3.5:6: read: connection timed out": false,
		"EOF":                            true,
		"read: connection reset by peer": true,
	}
	for e, want := range cases {
		if err := error(fmtErr(e)); isCertRejection(err) != want {
			t.Fatalf("%q → %v，期望 %v", e, !want, want)
		}
	}
}

type fmtErr string

func (e fmtErr) Error() string { return string(e) }

var _ = binary.BigEndian
