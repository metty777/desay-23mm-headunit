package main

import (
	"bufio"
	"net"
	"testing"
	"time"
)

func TestMQTTCONNECT(t *testing.T) {
	client, server := net.Pipe()
	var p []byte
	addStr := func(s string) {
		p = append(p, byte(len(s)>>8), byte(len(s)))
		p = append(p, s...)
	}
	addStr("MQTT")
	p = append(p, 4, 0xC2, 0, 60) // level, flags(username|password|clean), keepalive
	addStr("car-6f3a1c")
	addStr("wecar")
	addStr("s3cr3t-pw")
	pkt := append([]byte{0x10}, mqttRL(len(p))...)
	pkt = append(pkt, p...)

	go func() {
		client.Write(pkt)
		time.Sleep(300 * time.Millisecond)
		client.Close()
	}()
	handleMQTT(server, bufio.NewReader(server), "127.0.0.1", 1)
}
