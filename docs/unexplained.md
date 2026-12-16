# 「盘面变化无法用一步合法着法解释」根因与修复

日志来源：`tools/xq_run3..7.log`、`tools/xq_live*.txt`、`tools/xq_full.txt`。
**415 次事件 / 25 组不重复**。分析器 `tools/ExplainFail.java`，结果 `tools/tmp/explain-out.txt`。

## 怎么把基准盘面还原出来的

`AutoDriver.diffCells(a, b)`（`AutoDriver.kt:1535`）的格式是 `-pq(r,f)` / `+pq(r,f)` / `~pq(r,f)`，
p = 基准格内容、q = 读到格内容、`'.'` = 空。所以「读到的 FEN + 差异字段」就能**精确反推基准**，
不用去重建 `lastFen` 的历史（第一次那么做错了：漏了 `lastFen = expected` 和 `lastFen = shot.fen`
的七个赋值点，把 7 组误判成「掉帧」）。

`xq_tail.txt` / `xq_tail2.txt` 里的 32 次**没有** `差异=` 字段（老版本日志），只能算「无法分析」。

## 结论表

| 类别 | 组数 | 说明 |
|---|---|---|
| 掉帧（基准落后） | 1 | 3 个半回合，`a0b0 h7e7 b0b4`，×4 次 |
| 识别错 | 16 | 见下 |
| 没有差异字段 | 8 | 老日志，无法分析 |
| 基准本身不合法 | 0 | — |

**浮窗压着棋盘只有 1 组 / 不相交 16 组 —— 遮挡不是主因。**

## 识别错 16 组的分布

差异格数：`{1=5, 2=2, 3=2, 4=2, 26=2, 39=1, 40=2}`

### 现在被 app 侧 `restoreToBase` 兜住（5 组）

差异只有 1 格，或全部是「同色非空换子」→ 还原后正好等于基准 → **对手根本没走**。
app 直接判「盘面没变，继续等」，不再白重读 5 次再把基准丢掉。

| 事件数 | 差异 |
|---|---|
| ×18 / ×12 / ×12 / ×6 | `(6,4):C→R` `(6,3):C→R` `(6,7):C→R` —— **红炮读成红车，最高频** |
| ×9 | `(6,1):P→p` —— 红兵读成黑卒（单格，跨色） |

代码：`AutoDriver.kt` `step()` 里 `mv == -1` 分支 + `restoreToBase()`。
判据是「还原后正好等于基准」，不是「还原后能解释」，所以不会误放行。

### 整盘重排（5 组，26~40 格，约 100 次事件）

网格定位飘了或换了界面，不是棋子分类问题。
**本轮已修**：`BoardVision.read()` 的圆盘晶格分支现在 `if (better || f.inl >= 16)` 就替换投影网格
—— 圆盘晶格是纯几何的，与皮肤/模板库无关。需新日志确认。

### 少格但含「凭空出现 / 消失」（7 组）

| 事件数 | 差异 |
|---|---|
| ×30 | `(6,6):.→n (7,8):n→. (9,6):.→B` |
| ×25 | `(1,1):N→. (2,3):.→N (6,4):.→n (7,6):n→N` |
| ×20 | `(7,1):c→. (7,7):r→C` |
| ×20 | `(4,2):r→. (4,3):.→P (9,2):.→r` |
| ×10 | `(1,2):.→c (3,3):.→N (4,5):N→. (9,2):c→B` |
| ×6 | `(7,1):C→c (9,8):c→C` —— 红黑炮互换 |
| ×4 | `(2,4):.→c (2,7):c→. (5,1):.→R (9,0):R→.` |

其中跨色的（`C↔c`、`P→p`、`r→C`）**本轮已修**：颜色校正阈值 `>40/<20` 改成 `>=45/<=38`，
且颜色校正不再被「唯一性兜底 / 超编改判 / 子力超编自愈」三处重判覆盖。
剩下的「凭空出现 / 消失」是同格定位问题（选中框、阴影、落子动画残影），**没有修**。

## 顺手修掉的一个真 bug

`step()` 里的守卫原先是：

```kotlin
if (!pureOpening && shot.fen.substringBefore(' ') != baseFen)
```

`baseFen`（= `lastFen`）可能是 `expected`，**带一个走子方后缀**；而 `shot.fen` 是
`BoardVision.fen()` 输出的纯 10 行。只比一半 ⇒ 永远判「变了」⇒ `moverByLegalMove` 因
`prev == cur` 返回 -1 ⇒ 白记一次「无法解释」。已改成两边都 `substringBefore(' ')`。

## 还没做的

- 手机已断开（`adb: command not found`），**没有新日志验证本轮修复**。
  `AutoReader.dumpLastFrame()` 已接好（`unexplained == 1` 和 `>= 5` 各存一张到
  `getExternalFilesDir(null)/fail-frames/`，只留最近 8 张），下次跑就能拿到整盘重排的证据帧。
- 2 半回合只允许「对手连走两步」（`moverByLegalMove` 里 `if (side != 1 - mine) continue`），
  「我方 1 步 + 对手 1 步」被挡住。本轮精确分析里这类只有 1 组，收益有限，未改。
- 「凭空出现 / 消失」的单格误读没有专门处理（`restoreToBase` 只在差异恰好 1 格时兜住）。

## 复现

```bash
KSTD="E:/system/Desktop/xq-tools/gradle-home/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/1.9.23/dbaadea1f5e68f790d242a91a38355a83ec38747/kotlin-stdlib-1.9.23.jar"
CP="engine/build/classes/kotlin/main;$KSTD"
javac -encoding UTF-8 -cp "$CP" -d tools/tmp/bv tools/ExplainFail.java
java -Dfile.encoding=UTF-8 -cp "tools/tmp/bv;$CP" ExplainFail \
  tools/xq_run7.log tools/xq_run6.log tools/xq_run5.log tools/xq_run4.log tools/xq_run3.log \
  tools/xq_live.txt tools/xq_live2.txt tools/xq_live3.txt tools/xq_full.txt
# 结果在 tools/tmp/explain-out.txt（控制台是 GBK，会乱码，必须读文件）
```
