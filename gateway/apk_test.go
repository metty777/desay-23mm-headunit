package main

import (
	"encoding/json"
	"testing"
)

func TestInjectApk(t *testing.T) {
	cfg.injectApk = true
	cfg.apkMD5 = "df630aa0107b45f7da84d2ceb2824645"
	cfg.apkSize = 2605537
	cfg.apkSeen = 0
	if _, _, _, ok := maybeInjectApkUpgrade("gw.tai.qq.com", "/sota/v2/checkApkUpgrade"); ok {
		t.Fatal("首次应放行")
	}
	code, _, body, ok := maybeInjectApkUpgrade("gw.tai.qq.com", "/sota/v2/checkApkUpgrade")
	if !ok || code != 200 {
		t.Fatal("未注入")
	}
	var v map[string]interface{}
	if err := json.Unmarshal(body, &v); err != nil {
		t.Fatalf("JSON 非法: %v", err)
	}
	t.Logf("keys=%d data.url=%v len=%d", len(v), v["data"].(map[string]interface{})["url"], len(body))
}
