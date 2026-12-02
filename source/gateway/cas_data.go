// cas_data.go — 中间 CA 材料（开源版）
//
// 本文件不内置任何私钥。HTTPS 拦截需要一把车机信任库认可的中间 CA 及其私钥，
// 由使用者自行通过 -ca-file 提供（JSON，证书与私钥均为 base64 编码的 DER）：
//
//   {
//     "myca": {
//       "cn":    "Example Intermediate CA",   // 仅用于日志
//       "d":     1,                           // 仅用于日志
//       "cert":  "<中间 CA 证书，base64 DER>",
//       "cross": "<交叉证书 / 链尾证书，base64 DER>",
//       "key":   "<中间 CA 私钥，base64 SEC1（椭圆曲线）>"
//     }
//   }
//
// 启动时用 -ca-file <文件> -ca myca 选用。
package main

import (
	"encoding/json"
	"fmt"
	"os"
)

// caEntry 类型定义在 gateway.go；这里只负责从文件装填 casData。
type caFileEntry struct {
	CN    string `json:"cn"`
	D     int64  `json:"d"`
	Cert  string `json:"cert"`
	Cross string `json:"cross"`
	Key   string `json:"key"`
}

var casData = map[string]caEntry{}

func loadCasFile(path string) error {
	if path == "" {
		return fmt.Errorf("未指定 -ca-file：本仓库不附带任何 CA 私钥")
	}
	b, err := os.ReadFile(path)
	if err != nil {
		return err
	}
	var in map[string]caFileEntry
	if err := json.Unmarshal(b, &in); err != nil {
		return err
	}
	if len(in) == 0 {
		return fmt.Errorf("CA 文件里没有任何条目")
	}
	for k, e := range in {
		casData[k] = caEntry{CN: e.CN, D: e.D, Cert: e.Cert, Cross: e.Cross, Key: e.Key}
	}
	return nil
}
