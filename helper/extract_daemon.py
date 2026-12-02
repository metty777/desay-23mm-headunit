#!/usr/bin/env python3
"""从 BridgeService.java 里把守护脚本(DAEMON 字符串)原样抽出来写到文件，保证车机用的脚本和 Java 源码一致。
用法: python3 extract_daemon.py [输出文件]   默认 /tmp/daemon_v3.sh"""
import re, ast, sys, os
p = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'java/com/avalon/helper/BridgeService.java')
s = open(p, encoding='utf-8').read()
m = re.search(r'static final String DAEMON =\s*(.*?);\n', s, re.S)
if not m:
    sys.exit("DAEMON not found")
parts = re.findall(r'"((?:[^"\\]|\\.)*)"', m.group(1))
script = ''.join(ast.literal_eval('"' + x + '"') for x in parts)
out = sys.argv[1] if len(sys.argv) > 1 else '/tmp/daemon_v3.sh'
open(out, 'w', encoding='utf-8', newline='\n').write(script)
print("written", out, "lines", script.count("\n"), "bytes", len(script.encode()))
