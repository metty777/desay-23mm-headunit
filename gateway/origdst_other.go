//go:build !linux

package main

import "net"

// originalDst 在非 Linux 平台（本地单测）直接返回空
func originalDst(c net.Conn) (string, int) { return "", 0 }
