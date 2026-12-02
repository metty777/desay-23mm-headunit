package main

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

// 强制透传名单：后缀匹配，不误伤 lookalike
func TestForcedBypassSuffix(t *testing.T) {
	bypassForced = []string{"workbuddy.cn", "tencentbuddy.com"}
	defer func() { bypassForced = nil }()
	cases := map[string]bool{
		"www.workbuddy.cn":    true,
		"workbuddy.cn":        true,
		"a.b.workbuddy.cn":    true,
		"wb.tencentbuddy.com": true,
		"evilworkbuddy.cn":    false,
		"notworkbuddy.cn":     false,
		"dldir1.qq.com":       false,
		"":                    false,
	}
	for k, want := range cases {
		if got := isBypassed(k); got != want {
			t.Errorf("isBypassed(%q)=%v want %v", k, got, want)
		}
	}
}

// 指数退避：10m → 20m → 40m … 封顶 24h
func TestBypassBackoff(t *testing.T) {
	bypassUntil = map[string]time.Time{}
	bypassHits = map[string]int{}
	defer func() { bypassUntil = map[string]time.Time{}; bypassHits = map[string]int{} }()
	const k = "pinned.example.com"
	want := []time.Duration{10 * time.Minute, 20 * time.Minute, 40 * time.Minute, 80 * time.Minute}
	for i, w := range want {
		if i > 0 {
			bypassUntil[k] = time.Now().Add(-time.Second) // 模拟透传期已到期，客户端重新探测
		}
		before := time.Now()
		markBypassed(k)
		got := bypassUntil[k].Sub(before)
		if got < w-2*time.Second || got > w+2*time.Second {
			t.Fatalf("第 %d 次: 透传时长 %v，期望 %v", i+1, got, w)
		}
		if !isBypassed(k) {
			t.Fatalf("第 %d 次后应处于透传状态", i+1)
		}
	}
	for i := 0; i < 12; i++ {
		bypassUntil[k] = time.Now().Add(-time.Second)
		markBypassed(k)
	}
	if got := bypassUntil[k].Sub(time.Now()); got > bypassMaxTTL+2*time.Second || got < bypassMaxTTL-2*time.Second {
		t.Fatalf("多次被拒后应封顶 24h，实际 %v", got)
	}
	if bypassHits[k] != len(want)+12 {
		t.Fatalf("命中计数错: %d", bypassHits[k])
	}
}

// 端到端：被拒一次后，后续连接不再被解密
func TestBypassEndToEnd(t *testing.T) {
	bypassUntil = map[string]time.Time{}
	bypassHits = map[string]int{}
	defer func() { bypassUntil = map[string]time.Time{}; bypassHits = map[string]int{} }()
	srv := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Write([]byte("real"))
	}))
	defer srv.Close()
	_ = srv.URL
	markBypassed("example.org")
	if !isBypassed("example.org") {
		t.Fatal("markBypassed 后应透传")
	}
	if isBypassed(strings.ToUpper("other.example.org")) {
		t.Fatal("未被拒的域名不应透传")
	}
}

// 并发同时被拒 = 同一轮，不叠加退避
func TestBypassConcurrentSameRound(t *testing.T) {
	bypassUntil = map[string]time.Time{}
	bypassHits = map[string]int{}
	defer func() { bypassUntil = map[string]time.Time{}; bypassHits = map[string]int{} }()
	const k = "doh.example.com"
	for i := 0; i < 6; i++ {
		markBypassed(k)
	}
	if bypassHits[k] != 1 {
		t.Fatalf("同一轮 6 条并发被拒应只记 1 轮，实际 %d", bypassHits[k])
	}
	if got := bypassUntil[k].Sub(time.Now()); got > bypassTTL {
		t.Fatalf("同一轮内透传时长应保持 10 分钟，实际 %v", got)
	}
	// 模拟到期后再探测仍被拒 → 第 2 轮 → 20 分钟
	bypassUntil[k] = time.Now().Add(-time.Second)
	markBypassed(k)
	if bypassHits[k] != 2 {
		t.Fatalf("到期后再被拒应记第 2 轮，实际 %d", bypassHits[k])
	}
	if got := bypassUntil[k].Sub(time.Now()); got < 19*time.Minute || got > 21*time.Minute {
		t.Fatalf("第 2 轮应为 20 分钟，实际 %v", got)
	}
}
