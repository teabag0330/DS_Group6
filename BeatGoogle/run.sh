#!/bin/sh
# 編譯並啟動 Beat Google 伺服器
set -e
cd "$(dirname "$0")"
rm -rf out
javac -encoding UTF-8 -d out $(find src -name "*.java")
java -cp out server.WebServer
