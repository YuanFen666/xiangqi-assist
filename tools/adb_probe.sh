#!/usr/bin/env bash
# 探测手机状态并抓一帧：所有 adb 调用都重定向到文件并放后台，避免 adb server 挂住管道
ADB="/e/system/Desktop/xiangqi-assist/sdk/platform-tools/adb.exe"
OUT=/tmp/adbprobe
rm -rf "$OUT"; mkdir -p "$OUT"

"$ADB" start-server >/dev/null 2>&1 &
sleep 2

"$ADB" devices -l > "$OUT/devices.txt" 2>&1 &
"$ADB" shell wm size > "$OUT/size.txt" 2>&1 &
"$ADB" shell wm density > "$OUT/density.txt" 2>&1 &
"$ADB" shell getprop ro.product.model > "$OUT/model.txt" 2>&1 &
"$ADB" shell getprop ro.build.version.release > "$OUT/android.txt" 2>&1 &
"$ADB" exec-out screencap -p > "$OUT/frame.png" 2>"$OUT/screencap.err" &
sleep 8

echo "=== devices ==="; cat "$OUT/devices.txt"
echo "=== model / android ==="; cat "$OUT/model.txt"; cat "$OUT/android.txt"
echo "=== size / density ==="; cat "$OUT/size.txt"; cat "$OUT/density.txt"
echo "=== frame ==="; ls -l "$OUT/frame.png" 2>/dev/null | awk '{print $5" bytes"}'
head -c 120 "$OUT/screencap.err" 2>/dev/null
