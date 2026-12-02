package main

import "testing"

func TestInjectXML(t *testing.T) {
	cfg.inject = true
	cfg.apkPath = "/tmp/AvalonGateway.apk"
	cfg.apkMD5 = "df630aa0107b45f7da84d2ceb2824645"
	cfg.apkSize = 2605537
	code, ctype, body, ok := maybeInject("dldir1.qq.com", "/weixin/android/car/2.0/update.xml")
	if !ok {
		t.Fatal("未注入")
	}
	t.Logf("code=%d ctype=%s\n%s", code, ctype, string(body))
}
