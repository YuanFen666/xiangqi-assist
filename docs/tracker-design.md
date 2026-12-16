# 皮肤无关识别：身份追踪（Tracker）

> 用户要求（2026-12-07 18:02）：「不要再对棋盘皮肤做适配，想办法做不受棋盘影响的识别」。

## 一句话

**不认字，只认「哪格有子、是红是黑」，再靠「一步合法着法」把上一帧的身份搬过来。**
子跟着格子走，所以棋子写什么字体、棋盘是什么木纹，都不影响结果。

## 为什么这条路成立

盘面只会因一步合法着法而变，而一步着法在「占位 + 颜色」上留下的痕迹是唯一的：

| 情形 | 起点 | 终点 |
|---|---|---|
| 普通走子 | 有子 → 空 | 空 → 有子（同色） |
| 吃子 | 有子 → 空 | 异色 → 另一色 |

所以只要能可靠读出占位和颜色，就能从上一帧的**身份**盘面推出这一帧的身份。
反过来，**只差一格**的差异不可能是一步着法（一步至少动两格），直接当识别噪声丢掉。

这两件事都是皮肤无关的：

- **占位**：纯几何 —— 圆盘覆盖率 `bright`（棋子度图 `pn` 在半径 R 内的占比）+ 外圈 `ring`。
- **颜色**：纯色度 —— `redness()` = 圆盘内 (R − B) 均值，`>= 45` 判红、`<= 38` 判黑。

字形模板（`bestMatch`）只在三种时候需要：① 冷启动锚点；② 追丢后重新锚定；③ 非标准开局（残局 / 让子）。

## 顺带治好的三个老毛病

1. **换皮肤字形对不上** —— 木纹皮肤的行书「將」被炮抢走（score 0.504 vs 0.419），整盘缺黑将 → 报「帅/将数量不对」。现在不靠字形。
2. **光圈格在 N/R 之间抖** —— 「上一步走的子」带白环，字形分在两可之间，两种读法都满足兵种上限 → `出招前复查：盘面已变` 无限重读。现在单格差异直接当噪声。
3. **像素闸门把坏盘面锁死** —— `棋子像素未变 → 沿用上一帧识别结果` 一旦读到坏盘面就永久沿用。身份来自追踪，不来自缓存。

## 代码

### 新增 `engine/src/main/kotlin/xq/vision/Tracker.kt`

`object Tracker`：

| 成员 | 作用 |
|---|---|
| `board: CharArray?` | 90 格身份（盘面坐标，rank0 = 黑方底线），`' '` 空 |
| `flipped: Boolean` | 屏幕是否倒的（红在上）。锚定时定死，整局不变 |
| `side: Int` | 轮到谁走，每走一步翻一次 |
| `lastNote: String` | 最近一次 `update` 的结论（诊断） |
| `reset()` | 清空 |
| `anchor(fen, flipped, side)` | 用可信盘面开始追踪 |
| `fen()` / `fullFen()` | 身份盘面 → FEN（`fullFen` 带走子方） |
| `update(occScreen): Int` | 0=没变或单格噪声 / 1=走了一步 / 2=连走两步 / -1=追丢 |
| `openingAnchor(occScreen): Pair<String,Boolean>?` | 占位形状是标准开局就返回 `(OPENING_FEN, flipped)`，两种朝向都试 |

`update` 的判定顺序：`diff` 空 → 0；`diff.size == 1` → 0（单格噪声）；`diff.size == 2` 且起点腾空 / 终点落子 / 颜色一致 / `isLegalPosition` 通过 → 应用并翻 `side`；否则 `tryTwo`（枚举两步，兜「漏了一帧」）；再不行 → -1 追丢。

`isLegalPosition(b, mover)`：`Position(fenOf(b) + (mover==RED?" b":" w") + " - - 0 1")` 后 `!p.inCheck(mover)` —— 走完不能把自己送将。

### 改 `engine/src/main/kotlin/xq/vision/BoardVision.kt`

- `scan()` 加两个参数：`argb: IntArray? = null`、`occupancyOnly: Boolean = false`。
  `occupancyOnly` 时在 `bestMatch` **之前** `continue`，`piece` 写 `redness` 判出的 `'R'/'B'/'?'`，`score` 写 1.0。
- 新增 `fun occupancy(argb, w, h, grid, reach = 18): CharArray` —— 90 格屏幕行优先（`ri*9+fi`），`' '/'R'/'B'/'?'`。**不碰模板**（`tpl = emptyList()`）。
- 新增诊断字段 `lastOccCells`、`occDebug`，以及 `private val RING_OK = 0.85`。
- `occupancyOnly` 分支里的假子过滤：`if (ring < RING_OK && !discOk(...)) continue`。
  **不能无条件用 discOk** —— s4 那套皮肤棋子只有 0.35×格距，无条件否决会砍掉 7 个真子（31 → 24）。
  `RING_OK = 0.85` 是量出来的：now8 左上角假子 `ring=0.79`（要挡），s4/sb2/board_now 棋盘边缘真子 `ring=0.86~0.88`（要留）。可用 `-Dxq.ringok=` 调。

## 实测数据（2026-12-07）

### 占位通道 vs 字形识别（`VisionMainKt <图> <模板> occ`）

十张截图、五套皮肤：

| 图 | 占位数 | 字形子数 | 不一致 | 耗时 |
|---|---|---|---|---|
| now8（木纹，翻盘） | 25 | 25 | **0 ✓** | 90ms |
| sb1（深蓝） | 32 | 32 | **0 ✓** | 197ms |
| sb2（深蓝） | 32 | 32 | **0 ✓** | 151ms |
| dev11 | 32 | 32 | **0 ✓** | 102ms |
| board_now | 32 | 32 | **0 ✓** | 120ms |
| s1（米黄） | 32 | 32 | **0 ✓** | 518ms |
| s2（米黄） | 32 | 32 | **0 ✓** | 506ms |
| s3（米黄） | 26 | 27 | 3 ✗ | 158ms |
| s4 | 31 | 31 | **0 ✓** | 125ms |
| s5（米黄） | 32 | 32 | **0 ✓** | 515ms |

9/10 逐格一致。s3 差 3 格（两个棋盘边缘真子被 `discOk` 砍掉 + 一个多出来的），而 s3 的字形读数本身就可疑（回归里它的 FEN 靠 `PosCheck` 兜底才合法）。

### Tracker 合成序列（`VisionMainKt <图> <模板> tracksyn`）

拿真截图的占位当起点，用引擎生成 14 步合法着法，每步把「走完之后的占位」喂给 `Tracker.update`，核对推出的身份与引擎局面逐字一致。

**10 张图 × 14 步 = 140/140 全对。**

最关键的一组：**s1 / s2 / s5（米黄皮肤）字形识别完全读错** ——

```
字形读出 = rrpnrapbr/9/1r5r1/p1p1p1n1n/9/9/P1P1P1B1B/1N5N1/9/ANPANAPNA   ← 32 子全错，身份一塌糊涂
开局锚定 = rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR   ← 一个字形都没认，身份全对
合成序列：通过 14 / 失败 0
```

这就是「不受棋盘影响」的意思：字形通道在这套皮肤上彻底失效，追踪通道照样给出正确身份。

## 还没做

1. **app 侧接入**（`app/src/main/java/com/xq/assist/AutoReader.kt` 703 行 / `AutoDriver.kt` 2124 行）：
   - 每帧先跑 `occupancy()` 喂 `Tracker`；「没变 / 走一步」直接用追踪盘面，**不跑字形识别**（省掉 800~3000ms）；
   - 「追丢」才跑 `read()` 重新锚定；
   - 冷启动用 `Tracker.openingAnchor()`；非标准开局（残局 / 让子）先用 `read()` 读一盘再进追踪；
   - 网格来源：沿用 `read()` 定一次，之后每帧复用（`occupancy` 需要 `Grid`）。
2. 皮肤自检页面不在 xq2 仓库（`xiangqi-assist` 目录不存在），要么找到它，要么让它跟着新架构改。
3. 手机实跑验证（每次重装后 ColorOS 会解绑无障碍，需手动关一次再开）。

## 复现命令

```bash
cd /e/system/Desktop/xq2
export PATH="/e/system/Desktop/xq-tools/gradle-8.9/bin:$PATH"
export GRADLE_USER_HOME="E:/system/Desktop/xq-tools/gradle-home"
gradle --no-daemon :engine:compileKotlin :pc:compileKotlin

KSTD="E:/system/Desktop/xq-tools/gradle-home/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/1.9.23/dbaadea1f5e68f790d242a91a38355a83ec38747/kotlin-stdlib-1.9.23.jar"
CP="pc/build/classes/kotlin/main;engine/build/classes/kotlin/main;$KSTD"
T=app/src/main/assets/tpl/pieces.bin

java -Dsun.stdout.encoding=UTF-8 -cp "$CP" xq.pc.VisionMainKt <图> "$T" occ       # 占位 vs 字形
java -Dsun.stdout.encoding=UTF-8 -cp "$CP" xq.pc.VisionMainKt <图> "$T" tracksyn  # Tracker 合成序列
java -Dxq.ringok=0.82 ... occ                                                     # 调假子门槛
```
