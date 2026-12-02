package main

import (
	"bufio"
	"bytes"
	"io"
	"testing"
)

func frame(t byte, body []byte) []byte {
	out := []byte{t}
	n := len(body)
	for {
		b := byte(n % 128)
		n /= 128
		if n > 0 {
			b |= 0x80
		}
		out = append(out, b)
		if n == 0 {
			break
		}
	}
	return append(out, body...)
}

func TestPumpMQTT(t *testing.T) {
	var buf bytes.Buffer
	// SUBSCRIBE: pid=1, topic=car/68daa/cmd, qos0
	topic := "car/68daa16458b55c01cc0536fe/cmd"
	sub := []byte{0, 1, byte(len(topic) >> 8), byte(len(topic))}
	sub = append(sub, topic...)
	sub = append(sub, 0)
	buf.Write(frame(0x82, sub))

	// PUBLISH: topic=car/68daa/status, payload "ok"
	t2 := "car/68daa16458b55c01cc0536fe/status"
	pub := []byte{byte(len(t2) >> 8), byte(len(t2))}
	pub = append(pub, t2...)
	pub = append(pub, 'o', 'k')
	buf.Write(frame(0x30, pub))

	pumpMQTT(io.Discard, bufio.NewReader(&buf), "C→S")
}
