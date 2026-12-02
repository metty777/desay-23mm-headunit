#!/usr/bin/env python3
"""从 BridgeService.java 里把守护脚本(DAEMON 字符串)原样抽出来写到文件，保证车机用的脚本和 Java 源码一致。
用法: python3 extract_daemon.py [输出文件]   默认 ../bridge/daemon.sh
说明：DAEMON 字符串里用 " + DAEMON_VER + " 拼进了版本号常量，这里会把常量的整数值代入。"""
import re, ast, sys, os
p = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'java/com/avalon/helper/BridgeService.java')
s = open(p, encoding='utf-8').read()
m = re.search(r'static final String DAEMON =\s*(.*?);\n', s, re.S)
if not m:
    sys.exit("DAEMON not found")
expr = m.group(1)
ver = re.search(r'static final int DAEMON_VER = (\d+);', s)
if not ver:
    sys.exit("DAEMON_VER not found")
expr = expr.replace('" + DAEMON_VER + "', ver.group(1))
parts = re.findall(r'"((?:[^"\\]|\\.)*)"', expr)
rest = re.sub(r'"(?:[^"\\]|\\.)*"', '', expr)
if not re.fullmatch(r'[\s+]*', rest):
    sys.exit("DAEMON 表达式里还有无法求值的部分: " + rest.strip())
script = ''.join(ast.literal_eval('"' + x + '"') for x in parts)
out = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'bridge', 'daemon.sh')
open(out, 'w', encoding='utf-8', newline='\n').write(script)
print("written", out, "lines", script.count("\n"), "bytes", len(script.encode()), "ver", ver.group(1))
