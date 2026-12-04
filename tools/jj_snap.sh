#!/usr/bin/env bash
# 拉起 JJ 象棋 → 等界面稳定 → 抓一帧到 $1（默认 /tmp/shot.png）
# 所有 adb 调用都带硬超时，避免 adb server 挂住管道导致整条命令卡死。
ADB="/e/system/Desktop/xiangqi-assist/sdk/platform-tools/adb.exe"
PKG="cn.jj.chess.nearme.gamecenter"
OUT="${1:-/tmp/shot.png}"

run_to() {   # run_to <秒> <命令...>
  local t="$1"; shift
  local f=/tmp/_adb_out.txt
  : > "$f"
  "$ADB" "$@" > "$f" 2>&1 &
  local p=$!
  for ((i = 0; i < t; i++)); do sleep 1; kill -0 "$p" 2>/dev/null || break; done
  kill "$p" 2>/dev/null
  wait "$p" 2>/dev/null
  cat "$f"
}

run_to 3 start-server >/dev/null

if [ "${2:-launch}" = "launch" ]; then
  echo "拉起 $PKG"
  run_to 12 shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 | tail -3
  sleep 9
fi

echo "抓帧 -> $OUT"
"$ADB" exec-out screencap -p > "$OUT" 2>/dev/null &
P=$!
for ((i = 0; i < 25; i++)); do sleep 1; kill -0 "$P" 2>/dev/null || break; done
kill "$P" 2>/dev/null
wait "$P" 2>/dev/null
ls -l "$OUT" | awk '{print $5" bytes"}'
