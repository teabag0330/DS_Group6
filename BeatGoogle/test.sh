#!/bin/sh
# 編譯並執行不需網路的自我測試
set -e
cd "$(dirname "$0")"
rm -rf out-test
javac -encoding UTF-8 -d out-test $(find src test -name "*.java")
java -cp out-test SelfTest
rm -rf out-test
