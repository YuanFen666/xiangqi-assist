# 皮肤无关化（识别不再依赖棋盘皮肤）

> 目标：换一套棋子/棋盘皮肤，识别照样准。做法是「通用模板兜底 + 皮肤自标定」，
> 自标定的冷启动靠**占位形状**而不是字形。

## 一、结论先看

| 皮肤 | 盘面中位色 | 通用模板库表现 | 自标定后 |
| --- | --- | --- | --- |
| 米灰绿（sb1 / dev11） | 163,166,143 | 32 子 0 低置信 | — |
| 深蓝（sb2 / board_now / s3 / s4） | 52,65,83 | sb2 0 低置信；s3 8 低置信、s4 4 低置信 | s3 → 3、s4 → **0** |
| 米黄（s1 / s2 / s5） | 232,196,138 | **32 子全部低置信，0 高分** | **32 子 0 低置信 32 高分，FEN 全对** |

米黄皮肤是「通用模板完全失效」的极端样本：读出来是 `rrpnrapbr/9/1r5r1/p1p1p1n1n/...`
（字全认错），但**哪格有子全对**。自标定把它救回来了。

## 二、四层改动

### 1. 网格定位：圆盘晶格优先于投影峰值（`BoardVision.read`）

原逻辑：只有当圆盘晶格的「高分格子数」比投影网格多时才替换。模板库对未知皮肤不准时
两边都是 0~1 的噪声，偏掉的投影网格靠运气赢 —— 实测 `tpln=16` 读 sb1 得
`y0=804 dy=129.0`（真实 `y0=790 dy=131.0`），**y0 偏 14px**。

改成 `if (better || f.inl >= 16)`：圆盘晶格是纯几何的，有 ≥16 个真实圆盘落在格点上
就比投影峰值可靠，与皮肤/模板库无关。修后 `x0=82 dx=134.4 y0=787 dy=130.0`（差 3px 内）。

### 2. 颜色校正不再被后面的重判覆盖（`BoardVision.read`）

**这是历史上「炮在 f9 被读成 R，还顺手把黑车判成红车」的真正机制。**
颜色校正原本跑在「唯一性兜底」「超出的低分格子改判」「子力超编自愈」三处重判**之前**，
这三处把 `alt.first` / `m.first` / `want` 直接写回 `cells[i]` 与 `board`，
带着模板自己的大小写回来，把颜色校正覆盖掉。

修法：颜色校正抽成 `read()` 内的局部函数 `recolor(i)`，在①唯一性兜底之后、
②超编改判之后、③子力超编自愈之后各调一次，并在统计 `low` 之前再兜底一遍。

阈值同时收紧：`rd > 40 / < 20` → **`rd >= 45 / <= 38`**。
实测红子 148~274、黑子 5~35，两头余量 ≥10；原 20~40 的模糊带正好装进
青石板皮肤的黑子 28~35，交给皮肤相关的模板决定。

### 3. 皮肤自标定（`BoardVision.calibrate`）

用一帧**已知正确**的盘面给这套皮肤现造模板：

- `SKIN_PER_PIECE = 6`，每种棋子留 6 条、满了 `removeFirst()`（滑动窗口）。
- **朝向用红度判，不用「自己认自己」**：第一版用 `selfHits`（两种朝向各造模板再自己认），
  实测 `正向自认=32/32 反向自认=32/32` —— 开局是 180° 对称的，标签跟着位置一起转，
  两套都能满分，判据失效。改用 `agree(c)` 数「标签大小写与 `redness()` 是否一致」，
  实测 `正向=32/32 反向=1/32`，决定性。
- 落盘：`saveSkinTemplates` / `loadSkinTemplates`（XQT1 格式，与 `pieces.bin` 相同），
  皮肤颜色写同名 `.color` 边车文件。

### 4. 换皮肤保护（`skinColor` + `sameSkin`）

`calibrate` 会把已有 `skinTpl` 条目带进新的滑动窗口，换皮肤后新皮肤会继承上一套皮肤的
样本；旧样本在新皮肤上的余弦分数正好卡在 0.4~0.6，会抢走不少格子
（实测米灰绿模板读米黄盘面：`自标定命中=218`，读成 `pcpapapcp/9/1r5p1/...`）。

- `boardColor(argb, w, h, grid)`：棋盘矩形内 step 采样的各通道中位数。棋子只占约 17% 面积，
  中位数一定是盘面底色。
- 判定：任一通道差 >45 就算换了皮肤。4 套皮肤两两差 90 以上，同一套内部差 <10。
- `AutoReader` 在标定**之前**查一次：换了就 `clearSkinTemplates()` 并重读同一帧。
- `calibrate` 内部也查一次（第二道防线），`fresh` 时不继承旧条目。

## 三、冷启动：占位形状（关键）

**问题**：`AutoReader.trusted()` 原本要求「读出来的 FEN 正好是标准开局 / 在开局库里」。
米黄皮肤下读出来是 `rrpnrapbr/...`，永远不 trusted → 永远不标定 → **死锁**。

**解法**：`BoardVision.openingFenIfShape(argb, w, h, grid, fen)` —— 不看字形，只看
「哪几格有子」+ 红黑朝向：

- 占位形状直接从 `OPENING_FEN` 推出来（`OPENING_SHAPE`），两边不会走样：
  `111111111 / 000000000 / 010000010 / 101010101 / 000000000 / 000000000 / 101010101 / 010000010 / 000000000 / 111111111`
- 红黑朝向：`redness() >= 45` 的子落在 rank 6..9（红方半场）要 ≥12 个、
  落在 rank 0..3（黑方半场）要 ≤3 个。留余量是因为个别子被光晕或选中框盖住时红度会掉。

**实测**（9 张图）：

```
sb1 / sb2 / dev11 / board_now / s3 / s4  → 开局形状=否   （都是中局，零误报）
s1 / s2 / s5                              → 开局形状=rnbakabnr/...  （米黄，字全认错但形状对）
```

## 四、验证命令

```bash
export PATH="/e/system/Desktop/xq-tools/gradle-8.9/bin:$PATH"
export GRADLE_USER_HOME="E:/system/Desktop/xq-tools/gradle-home"
gradle --no-daemon :app:compileDebugKotlin :pc:compileKotlin :engine:compileKotlin -q

KSTD="E:/system/Desktop/xq-tools/gradle-home/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/1.9.23/dbaadea1f5e68f790d242a91a38355a83ec38747/kotlin-stdlib-1.9.23.jar"
CP="pc/build/classes/kotlin/main;engine/build/classes/kotlin/main;$KSTD"
TPL="app/src/main/assets/tpl/pieces.bin"

# 单图识别（带全部诊断：定位方式 / 中位色 / 开局形状 / 换皮肤判定 / 自标定命中）
java -Dsun.stdout.encoding=UTF-8 -cp "$CP" xq.pc.VisionMainKt <图> $TPL

# tpln=N 削残模板库模拟「未知皮肤」；calib=<fen> + calibsrc=<图> 做跨图标定
java -Dsun.stdout.encoding=UTF-8 -cp "$CP" xq.pc.VisionMainKt <图> $TPL tpln=16 \
  "calib=rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C2C4/9/RNBAKABNR" calibsrc=<标定源图>

bash tools/skin-regress.sh      # 无标定回归 + 换皮肤检测
bash tools/skin-generalize.sh   # 同皮肤跨局面泛化
```

**坑**：`calibsrc` 必须给 Windows 路径（`E:/...`）或相对路径，MSYS 的 `/e/...` Java 读不了，
会抛 `javax.imageio.IIOException: Can't read input file!`。

## 五、泛化实测（同皮肤、不同局面）

| 标定源 → 目标 | 无标定 | 标定后 |
| --- | --- | --- |
| sb2（深蓝）→ s3 | 28 子 8 低置信 19 高分，`2nnnn3/r4n3/1p2p2c1/...` | 3 低置信 25 高分，`2baka3/r4n3/1c2b2c1/...` |
| sb2（深蓝）→ s4 | 31 子 4 低置信 25 高分，`2nnn4/c3n4/1pncp1n2/...` | **0 低置信 31 高分**，`2bak4/c3a4/1rncb1n2/...` |
| sb1（米灰绿）→ dev11 | 32 子 **32 低置信 0 高分**，`ppppbpppp/9/1b5b1/p1p1B1p1p/...` | **0 低置信 32 高分**，FEN 全对 |
| s1（米黄）→ s2 / s5 | 32 子 32 低置信 | **0 低置信 32 高分**，FEN 全对 |

同皮肤判定全部 `该丢旧模板=false`，跨皮肤（sb1→s4、sb1→sb2、dev11→s5）全部 `true`。

## 六、已知边界

- 剩余错全是 車↔象/炮/兵、馬↔兵 混淆，因 `SKIN_PER_PIECE=6` 且样本只来自单一渲染状态
  （没有被选中/光晕/阴影覆盖的样子）。实战中每局会继续积累样本。
- 只标定「开局形状」和「开局库局面」两种可信盘面。从非标准局面开局的自定义残局不会触发
  自标定（可后续用 `AutoDriver.moverByLegalMove` 反推的盘面扩展可信来源）。
- 试过拿不同皮肤做标定源（sb1 → sb2），**实验作废**：两者不是同一套皮肤
  （盘面中位色 163,166,143 vs 52,65,83；圆盘半径/格距 0.354 vs 0.385）。
