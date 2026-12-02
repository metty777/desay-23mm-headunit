#!/bin/bash
# 交叉编译车机网关（在手机上运行，arm64）
# 需要 Go 1.21+。输出：gateway_arm64
set -euo pipefail
cd "$(dirname "$0")"
GO=${GO:-go}
GOOS=android GOARCH=arm64 CGO_ENABLED=0 "$GO" build -trimpath -o gateway_arm64 .
ls -la gateway_arm64
