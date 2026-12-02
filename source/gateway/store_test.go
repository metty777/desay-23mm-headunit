package main

import (
	"encoding/json"
	"testing"
)

func TestInjectStore(t *testing.T) {
	cfg.injectStore = true
	cfg.apkMD5 = "df630aa0107b45f7da84d2ceb2824645"
	cfg.apkSize = 2605537
	cfg.storeSeen = 0
	// 第一次应放行
	if _, _, _, ok := maybeInjectStore("23mmhi-api.autoai.com", "/wecockpit/agent/configureplatform/ydxf/v3/app/get"); ok {
		t.Fatal("首次应放行")
	}
	// 第二次应注入
	code, ctype, body, ok := maybeInjectStore("23mmhi-api.autoai.com", "/wecockpit/agent/configureplatform/ydxf/v3/app/get")
	if !ok || code != 200 {
		t.Fatalf("未注入 code=%d ok=%v", code, ok)
	}
	var v map[string]interface{}
	if err := json.Unmarshal(body, &v); err != nil {
		t.Fatalf("JSON 非法: %v", err)
	}
	data := v["data"].(map[string]interface{})
	mods := data["module_list"].([]interface{})
	m := mods[0].(map[string]interface{})
	t.Logf("ctype=%s modules=%d url=%v size=%v", ctype, len(mods), m["url"], m["size"])
}
