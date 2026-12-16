# 展开态浮窗压棋盘：位置钳制

## 原来的三个缺口

| 位置 | 原来的行为 | 问题 |
|---|---|---|
| `FloatPanel.moveToBottom()` | 写死 `lp.y = dm.heightPixels - h - 2dp` | 不看 `FloatHost.boardRect`。棋盘下沿偏低时照样压着 |
| `FloatPanel.setCollapsed()` | 只 `lp.y.coerceIn(0, screenH - h)` | 展开往下长 100dp，长出来的那截正好压到棋盘上 |
| `FloatPanel.snap()`（用户拖完松手） | 只夹屏幕内 | 用户拖到棋盘上就永远压着 |
| `FloatHost.pause()` | `if (!movedAway)` 才挪一次 | 棋盘换局后位置变了，浮窗永远压着、**每帧都藏一下（闪）** |

## 改法

新增 `FloatPanel.clampAwayFromBoard(lp, w, h, screenW, screenH): Boolean`（`FloatPanel.kt`）。
候选顺序：**棋盘下方 → 棋盘上方 → 棋盘右侧 → 棋盘左侧**，间隔 `6dp`。
本来就不相交直接返回 true；四个方向都放不下返回 false，交给 `FloatHost.pause()` 每帧隐藏。

调用点：
- `snap()` —— 先夹屏幕，再避让。
- `setCollapsed()` —— 改完高度后避让；展开时若四向都放不下，**保持收起**并打日志。
- `moveToBottom()` —— 先按老规则贴底，再避让；四向都放不下就 `setCollapsed(true)` 收起后重试。
- `moveToTop()` —— 优先 `boardRect.top - gap - cardHCollapsed`，棋盘顶到屏幕上沿才退回 `110dp`。
- `FloatHost.pause()` —— **每次相交都重新避让**（`moveToBottom` 幂等），去掉 `movedAway` 的一次性闸门。

## 验证

`tools/ClampCheck.java` 复刻这套几何逻辑，用日志里真实出现过的棋盘范围跑：

```bash
javac -encoding UTF-8 -d tools/tmp/bv tools/ClampCheck.java
java -Dsun.stdout.encoding=UTF-8 -Dfile.encoding=UTF-8 -cp tools/tmp/bv ClampCheck > tools/tmp/clamp-out.txt
```

（`System.out` 默认走 GBK，**必须加 `-Dsun.stdout.encoding=UTF-8`**，否则落盘文件不是 UTF-8。）

**真实棋盘范围 10/10 全部夹成功**（两种高度 × 五个起点）：

| 棋盘 | 结果 |
|---|---|
| `[36,745][1200,1999]`（`xq_run7.log`） | 10/10 ✓ |
| `[41,749][1198,1998]`（`xq_run7.log`） | 10/10 ✓ |
| `[36,745][1200,2100]`（棋盘下沿再低 100px） | 10/10 ✓ |

典型效果：起点 `(549,1000)` 压在棋盘正中 → 挪到 `(549,2020)`；起点 `(549,2400)` 展开态会出屏 → 夹回 `(549,2051)`。

**20 个失败全在两个编出来的极端棋盘上**（屏幕上沿只剩 300px、下沿只剩 172px）：

| 棋盘 | 结果 |
|---|---|
| `[36,300][1200,2600]` | 0/10，四向都放不下 |
| `[36,60][1200,2700]` | 0/10，四向都放不下 |

原因是几何上的：浮窗宽 `651px`（186dp × 3.5），屏幕宽 `1200px`，棋盘又占满整宽 ⇒
左右两侧**永远**放不下；上下两侧又各只有 300px / 172px，连收起态的 371px 都塞不进。
这种局面下 `clampAwayFromBoard` 返回 false，`moveToBottom` 会先收起再试一次，仍不行就
让 `pause()` 每帧隐藏 —— **只影响抓屏那一瞬间，不会一直闪**。

## 没做的

- 手机上没实跑（`adb: command not found`）。
- 棋盘占满整屏时没有「缩小浮窗」这一档，只能靠抓屏时隐藏。
- `snap()` 避让后仍把 `lp.x/lp.y` 写进 prefs —— 也就是说用户拖到棋盘上松手后，
  记住的是**避让后**的位置，下次启动直接就在好位置。这是有意的。
