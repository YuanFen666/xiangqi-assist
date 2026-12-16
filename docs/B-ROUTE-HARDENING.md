# B-ROUTE-HARDENING：fork（oxmaner）比 upstream（jjcheat）多的硬化逐段评估

对象：`vendor/jjcheat/src/vision/recognizer.js`（2046 行，上游） vs `vendor/oxmaner/src/vision/recognizer.js`（2627 行，fork，净 +581 行）。
上游已知 bug：`redTh: 0.012` 必须改 `0.20`（否则 16 个黑子被判红）；本文所有 "upstream" 数字都是**已改 redTh=0.20** 之后测的。

---

## 0. 结论（先看这一段）

- **现在不用移植任何一段。** 在唯一有逐格真值的 `phone1_dc` 上，upstream 改 redTh 后端到端 90/90；fork 同图 84/90。581 行硬化不是"上了更好"，在这张图上它反而贡献了 2 个新误报。
- **若要为换皮肤/换光照做储备，按这个顺序移：H1（河带红/黑墨判据）→ H2（背景亮度模型 devL）+ H3（Otsu 墨迹阈值）**，H2 与 H3 必须同一批做（H3 的 `inkThOcc` 由 H2 的 `calibrateBoardLevel` 产出，消费者散在 5 处）。
- **H4（2.1.56 自适应墨迹兜底）不要原样移植。** 实测它把 phone1_dc 的 **全部 59 个空格**都染出了假墨（0.005~0.243），是 r1c4/r8c4 两个误报的直接原因；在内存里把它关掉后，fork 的 `classifyByColor` 立刻从 88/90 变成 **90/90**。
- H5（faceR）、H6（dark 阈值 72→100）、H7（findPipRect ROI）、H9（BOARD_PRIOR 回调）当前**没有证据**表明需要，建议不移植；H8（alignGridToOpening）只在"手动四点标定偏差大 + 是标准开局"时有用，需要改管线，暂不移植。
- 如果只允许移一段：**移 H1**（约 15~20 行、可独立、风险最低）。

---

## 1. 实测证据（本仓库、可复跑）

工具：`tools/tmp/harden/recog.diff`（完整 diff，886 行）、`tools/tmp/harden/diag-phone1.js`（逐档诊断；注意它在第 86 行 `trk.startPieceMap` 处会崩——tracker 导出的是 `startPieceMap` 不是方法，档 1~4 的输出已正常打完）。
下面三组数字是把 fork 源码读进内存、字符串替换后 `Module._compile` 得到的，**没有改任何源码文件**。

### 1.1 逐档对照（phone1_dc，x0=78 dx=123.5 y0=735 dy=118.3，ratio=0.30）

| 画面 | upstream（redTh=0.20） | fork |
| --- | --- | --- |
| `classifyByColor`（学背景后） | **88/90**，假阳 **r4c4、r5c4** | **88/90**，假阳 **r1c4、r8c4** |
| `classifyByTemplate`（学模板后） | 70/90（20 假阴，模板按类别分组的已知问题） | 69/90（+1 假阳 r1c4） |
| `classify()` | 70/90 | 69/90 |
| 端到端 `process`（已知结论，本次未重跑） | **90/90，FEN 十行全对** | **84/90，fen=""，skipReason=illegal** |

### 1.2 两个误报格的真身

| 格 | 真值 | 谁读错 | meanL | inkR | redInkR | darkInkR | warmR | darkR | redR | faceR |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| r4c4 | `.` | upstream 读 B | 201.9 | 0.000 | 0 | 0 | 0.413 | 0 | 0 | — |
| r5c4 | `.` | upstream 读 B | 200.6 | 0.000 | 0 | 0 | 0.633 | 0 | 0 | — |
| r1c4 | `.` | fork 读 B | 191.0 | **0.238** | 0 | 0.238 | 0.241 | 0 | 0 | 0.300 |
| r8c4 | `.` | fork 读 B | 179.6 | **0.243** | 0 | 0.243 | 0.124 | 0 | 0 | 0.241 |

- **upstream 的两个误报**：`classifyByColor` 只靠 `warmR >= bg.warmThreshold`；这帧 `warmThreshold = 0.4127`，河界中心的 r4c4(0.413) / r5c4(0.633) 刚好过线。两格 `inkR=0`，根本没有棋子。`process` 靠后级置信度/稳定值逻辑把这两个吃掉了，所以 e2e 仍是 90/90。
- **fork 的两个误报**：`r1c4/r8c4` 是九宫对角线交叉点的棋盘装饰。fork 里它们的 `inkR` 从 0 变成 0.238/0.243，**全部来自 H4 的自适应墨迹兜底**：这两格"亮底 (meanL≥179) + 对比度≥45"触发兜底，把网格线/木纹重新切成了"墨"。

### 1.3 H4 的净效果：把 59 个空格全染上假墨

| | 空格有墨（inkR>0.005） | 空格最高 inkR | 空格 ≥0.13 的个数 | 真棋子 inkR 最小值 | `inkThOcc` |
| --- | --- | --- | --- | --- | --- |
| fork 原样 | **59/59** | **0.243** | 7 | 0.249 | 0.196 |
| fork 关掉 H4 块（内存替换 `if (wantPatch && patchL && n > 0) {` → `if (false && ...)`） | 2/59 | 0.007 | 0 | 0.249 | 0.130 |
| upstream（无 H4） | 2/59 | 0.007 | 0 | 0.249 | 无此字段 |

关掉 H4 后 `classifyByColor`：**90/90**（假阳 0、假阴 0、颜色错 0）。也就是说：**H2+H3 在这张图上是净收益（88→90），H4 是净损失（把 90 拖回 88）。**

### 1.4 H8 在 phone1_dc 上没有乱动

用真四角调 `alignGridToOpening`：71ms，`already=true, accepted=false, occHit=25, idOccHit=25, emptyHit=6, idEmptyHit=6, shift=0`，角点未被改。中局帧里"开局 32 子"先验不成立，它什么都没做——既没帮忙也没添乱。

### 1.5 证据强度说明（避免把注释当实测）

- **A 级 = 本仓库实测**：phone1_dc 的相关数字（上面 1.1~1.4）。
- **B 级 = fork 源码注释里记录的真机事故**（2026-11-16 等）：本仓库**没有那几张真机帧**，无法复现，只能作为"什么皮肤/光照下可能翻车"的线索。
- **C 级 = 推测/未验证**：文中会明确标出。
- 另外 6 张 `phone*.rgba` 无真值；phone4/5/7 连网格都没量，故**不做**"换皮肤正确率"的结论。

---

## 2. 逐段差异总表

| 编号 | 段 | upstream 行号 | fork 行号 | 估计净变化 | 性质 | 优先级 |
| --- | --- | --- | --- | --- | --- | --- |
| H1 | 河带（row4/5）红/黑墨特殊判据 | `classifyByTemplate` 1719–1733；`classifyByColor` 1945–1965（无河带分支） | `classifyByTemplate` 1941–1965；`classifyByColor` 2226、2236–2251 | ~15–20 行 | 判据补丁 | **P1（若移植，先移它）** |
| H2 | 背景亮度模型（hiTh/loTh/mad/boardL）+ `devL` 偏离 + hasFace 亮度替代 + matchCell 预筛 | `learnBackground` 1436–1505；`classifyByColor` 1951–1965；`classifyByTemplate` 1724–1738；`matchCell` 1573–1586 | `calibrateBoardLevel` 1663–1696（不含 Otsu 尾）；`learnBackground` 1582–1647；`classifyByColor` 2185–2270；`classifyByTemplate` 1928–1929、1966–1973；`matchCell` 1769–1800；常量 29–33 | ~90 行 | 需重构 | **P2（与 H3 同批）** |
| H3 | Otsu 墨迹阈值 `inkOtsuThreshold` + `inkThOcc` 接入 | 无对应；`classifyByTemplate` 1722 固定 0.085/0.22；`matchCell` 1586 只有 warmRatio；`classifyByColor` 1960 只有 warmR | `inkOtsuThreshold` 979–999；`calibrateBoardLevel` 1683–1696；`learnBackground` 1632–1645；`matchCell` 1788–1792；`classifyByTemplate` 1937–1944；`classifyByColor` 2224–2225 | ~35–45 行 | 单函数+接入 | **P2（与 H2 同批）** |
| H4 | 自适应墨迹兜底（2.1.56）+ `patchL/patchRi/patchDi` 采样数组 | 无 | `sampleCell` 1149–1151、1238–1240、1290–1343、1337–1338、1356–1358 | ~65–75 行 | 函数内嵌块 | **P0：禁止原样移植** |
| H5 | 白面检测 `faceR`（`L>=186 && rb>20`） | 无 | `sampleCell` 1177、1209、1237、1351 | ~5 行 | 死字段 | P4 不移植 |
| H6 | dark 亮度阈值 `L<72` → `L<100` | 1147、1209 | 1204、1274 | 2 个字面量 | 纯常量 | P4 不移植（未验证） |
| H7 | `findPipRect` 按 `pts` 圈 ROI + 循环起点 | 2000–2039（三参）；`sampleAll` 1299 调用 | 2314–2396（四参）；`sampleAll` 1445 调用 | ~25 行 | 纯性能 | P4 暂不 |
| H8 | `alignGridToOpening` 开局匹配滤波对齐 | 无；管线无调用 | 2397–2623（+导出 2626）；`tools/bundle.js` 865–875 调用、898 跳过 refineGrid | ~250 行（函数 ~227） | 需重构+改管线 | P3 按需 |
| H9 | `BOARD_PRIOR` 数值回调 | 475–479（0.065731/0.108391/0.2771/0.04835） | 485–496（0.0666/0.1078/0.2773/0.0484） | 4 个数 | 纯常量 | P4 不移植 |
| N | 非功能：`sampleAll` 注释被换成 2.1.96 残留、`classifyByTemplate` 返回换行、导出列表 | 1244–1254、1738、2041–2046 | 1367–1396、2170、2624–2627 | — | 噪音 | 不移植 |

> 注：任务简报里把 `inkCoreR / redInkCoreR / darkInkCoreR` 列为 fork 独有，实际**两版都有**（upstream `sampleCell` 1086/1180–1182/1233–1235，`classifyByTemplate` 1746–1748；fork 同样）。fork 的差别只是 H4 兜底会覆盖这三个值。真正的 fork 专属新增是 H1~H4、H5、H6、H7、H8、H9。

---

## 3. 逐段详情

### H1 河带（row4/5）红/黑墨特殊判据

- **行号**：upstream `classifyByTemplate` 1719–1733（`isRiverRow`、`inkTh = isRiverRow ? 0.22 : 0.085`、`hasInk`）；upstream `classifyByColor` 1945–1965（完全没有河带概念）。fork `classifyByTemplate` 1941–1965（`inkBase`/`inkTh = isRiverRow ? max(0.16, inkBase+0.05) : inkBase`、`hasInk = isRiverRow ? (inkR>=inkTh || redInkR>=0.06 || darkInkR>=0.15) : inkR>=inkTh`）；fork `classifyByColor` 2226（`isRiverSq`）、2236–2251（`occupied = redInkR>=0.06 || darkInkR>=0.15 || devL>0.25`）。
- **解决什么问题 / 触发条件**：河界两行写着「楚河」「汉界」+ 水纹，水纹在空格里产生假墨（fork 注释记录：最高 0.094，灰）；而站在河沿上的真棋子总墨被水纹冲淡到 0.108~0.18。两段区间重叠，所以**不能用「总墨迹抬高门槛」判河带**：
  - 抬高（upstream 的 0.22）：真子 `inkR` 0.108~0.18 < 0.22 → 丢子。fork 注释记录的真机事故（2026-11-22 12:24，截图 bad3）是 row5 两枚红兵整格丢失，引擎据此给出「车七进五」这种真实盘面走不通的着法（B 级证据）。
  - 不抬（只靠暖色）：空格 warmR 过线就误报——**phone1_dc 的 r4c4/r5c4 就是这种**（A 级证据：两格 inkR=0、warmR 0.413/0.633 > 0.4127，被 upstream 的 classifyByColor 读成黑子）。
  - fork 的解法：河带单独用**红墨分量 / 黑墨分量**判（空格 redInkR 恒 0、水纹 darkInkR ≤0.108；红子 redInkR 0.115~0.182、黑子 darkInkR 0.177~0.209），并保留亮度偏离 `devL>0.25` 兜底。
- **能否独立移植 / 耦合**：能。核心只用 `sampleCell` 现有字段（`inkR/redInkR/darkInkR`），`classifyByTemplate` 那段是独立表达式；`classifyByColor` 的 fork 版借用了 `bgModel.inkThOcc` 和 `devL`——不移植 H2/H3 时省掉 `devL` 项、`inkTh` 改用 `0.16` 或原 `0.22` 即可，不影响红/黑墨两个判据本身。`RIVER_RED_OCC=0.06 / RIVER_DARK_OCC=0.15` 是 fork 局部 `var`（2248–2249），不是模块常量，搬的时候直接带上。
- **移植难度**：单函数级（跨两个函数各改一小段），约 **15–20 行**。
- **优先级**：**P1**。如果只移一段，就是它：改动最小、判据来自明确的真机数字、在 phone1_dc 上不会制造新误报（它会顺带把 r4c4/r5c4 判空，只要 `classifyByColor` 的占位判据不再单靠 warmR——这一步需要 H2/H3 的 `inkR` 判据配合，或者最小改法：河带行 `occupied = (redInkR>=0.06 || darkInkR>=0.15 || warmR>=warmTh)`？不对——上表已证 r4c4 的 redInkR/darkInkR 都是 0，河带分支下它自然为空；非河带仍走 `warmR>=warmTh`。所以 H1 单独放到 upstream 的 `classifyByColor` 也能修掉那两个误报：河带行改用「红/黑墨分量」判占位，不看 warmR）。

### H2 背景亮度模型（hiTh/loTh/mad/boardL + `devL`）

- **行号**：fork 新增 `calibrateBoardLevel` 1663–1696（亮度部分 1663–1677、1694–1695）；fork `learnBackground` 1582–1647（`lv` 调用 1583、`vals.length<10` 早退 1591、`Object.assign({...}, lv)` 1632–1645）；fork `classifyByColor` 2185–2270（`lvOK` 2199、`devL` 2228–2233、`occupied` 2234–2261、非 lvOK 颜色兜底常量 2189–2193、颜色判定 2264–2267）；fork `classifyByTemplate` 1928–1929、1966–1973（`hasFace` 由 `warmR>=0.28` 换成 `meanL>hiTh || meanL<loTh`）；fork `matchCell` 1781–1799（空格预筛）；fork 常量 29–33。upstream 对应：`learnBackground` 1436–1505（没有 lv）、`classifyByColor` 1945–1966（只有 warmR）、`classifyByTemplate` 1724–1738（`hasFace = warmR>=0.28`）、`matchCell` 1573–1586（只有 `warmRatio<0.18`）。
- **解决什么问题 / 触发条件**：
  - 木色棋盘（199,167,112）R−B=87 也满足暖色定义，90 格 warmR 全在 0.7~0.9；交叉点深色网格线又让空格的 inkR 到 0.1~0.25 → 占位判据整盘误判。fork 注释记录 2026-11-16 真机 **81/90 格判有子**（实际 32 子）、verifyDiff 73（B 级证据）。
  - 浅木色盘面 + 黑字皮肤：棋子盘面亮度 L148~178 落在"空格亮度区间"里 → 2.1.59 真机帧判有子=6（B 级）。
  - fork 做法：以 90 格 meanL 的中位数为棋盘底色，用 MAD 自适应上下界；亮度偏离 `devL` 只做辅助（>0.25 兜底），占位主判据让给墨迹（H3）。`matchCell` 的空格预筛改成「无墨且亮度落在空格带」才算空——保住浅木色皮肤下的真棋子。
  - upstream 在哪会吃亏：`classifyByColor` 1960 的 `occupied = s.warmR >= warmTh` 在木色盘面必然大片误报；phone1_dc 上已经看到 2 个（r4c4/r5c4，warmR 0.413/0.633 vs 阈值 0.4127；process 把它们吃掉了，所以 e2e 没暴露）。`classifyByTemplate` 的 `hasFace = warmR>=0.28` 在木色棋盘上恒真，空格也能过第一关，全靠后面 `score<0.10` 兜底。
- **能否独立移植 / 耦合**：**不能只搬 `calibrateBoardLevel` 一个函数**——它产出 `hiTh/loTh/boardL/mad`，消费者有 4 处（`learnBackground`、`classifyByColor`、`classifyByTemplate`、`matchCell`），还得把 `inkThOcc` 一起接上（即 H3）。是 H2+H3 一整包。
- **移植难度**：需重构，约 **90 行**（亮度模型 ~15 + learnBackground 合并 ~10 + classifyByColor 改写 ~40 + classifyByTemplate hasFace ~5 + matchCell ~15 + 常量 5）。
- **优先级**：**P2**（与 H3 同批；在 H1 之后）。注意移植时 **`classifyByColor` 的默认 `redTh` 仍要设 0.20**——fork 源码 2188 还是 `redTh: 0.012`，只是 lvOK 路径改用红/黑墨分量判色、绕开了它；非 lvOK 兜底路径（2258–2267）仍会用到 `redTh`（仅当 `s.redR` 存在且 `hasInkStats` 为假时）。

### H3 Otsu 墨迹阈值 `inkThOcc`

- **行号**：fork 新增 `inkOtsuThreshold` 979–999；`calibrateBoardLevel` 尾部 1683–1696；`learnBackground` 合并 1632–1645；消费者 `matchCell` 1788–1792、`classifyByTemplate` 1937–1944、`classifyByColor` 2224–2225。upstream 无对应，固定 `0.085`（`classifyByTemplate` 1722，河带 0.22）或只靠暖色。
- **解决什么问题 / 触发条件**：2.1.60 真机帧——采样盘 47px 带进邻格细线，空格墨迹基线到 0.12，若用「中位数×2.2」=0.267，高过一半棋子的墨迹（0.18~0.26）→ 整盘判空。Otsu 在两簇之间找谷底（该帧 0.17：空格 ≤0.16、棋子 ≥0.18）。fork 用 `max(0.13, min(0.32, bestT))`，并把 `gap>=0.06 && bestT>=0.10` 当两簇可分；单峰（空盘/满盘）判 `ok=false`、返回 `th=0.30`。
- **upstream 在哪吃亏**：固定 0.085 在"空格基线 0.12"的皮肤上会把空格判有子（如果走 ink 判据的路径）；固定 0.22 河带又会杀真子（见 H1）。phone1_dc 实测：干净图 `inkThOcc=0.130`，与真棋子 inkR（最小 0.249）之间空档 0.12——安全。**注意**：fork 里 `inkOk/inkGap` 只写进 `bgModel` 和诊断，`classifyByColor/classifyByTemplate` **没有检查 `inkOk`**，单峰时照样拿 `0.30` 当阈值。这是 fork 自身的潜在弱点，移植时应补上"`inkOk=0` 时退回固定阈值或不出结论"。
- **能否独立移植 / 耦合**：`inkOtsuThreshold` 函数本身可独立；但要生效必须把 `inkThOcc` 注入 `bgModel` 并接到 3 个消费者上，和 H2 共用 `calibrateBoardLevel` 的返回结构。**和 H2 一起做**。
- **移植难度**：单函数 + 接入点，约 **35–45 行**。
- **优先级**：**P2**（与 H2 同批）。

### H4 自适应墨迹兜底（2.1.56）+ 采样数组

- **行号**：fork `sampleCell` 1149–1151（`patchL/patchRi/patchDi` 三个 `Float32Array(PW*PW)`）、1238–1240（填充）、1290–1343（兜底块本体）、1337–1338（覆盖 `coreInk/coreRedInk/coreDarkInk`）、1356–1358（返回 `inkCoreR/redInkCoreR/darkInkCoreR` 不变）。upstream 无。
- **解决什么问题 / 触发条件**：fork 注释称真机遇到"棋子盘面象牙白 L≈208、绝对阈值（`isRedInk`/`isDarkInk`）一个墨点都抓不到"→ `matchCell` 分数恒 0 → 整盘棋子被当空格丢掉，`verifyDiff` 正好等于开局子数 32（B 级）。触发条件：`absInk < 8/576` 且 patch 最高亮度 `hi>=190`、对比度 `contrast>=45`；然后用 `thr = lo + 0.40*contrast` 重切 patch，按 `patchRi>patchDi` 分红/黑；`mInk > n*0.55` 则清零。
- **实测问题（A 级）**：在 phone1_dc 这种浅色底上，**空格的平行条件同样成立**——空格 patch 的高亮木纹 + 网格线就够 `hi>=190 && contrast>=45`。结果 59/59 个空格全部被重切成"墨"（0.005~0.243，7 格 ≥0.13），2 格（r1c4/r8c4）越过 `inkThOcc=0.196` 被读成黑子。而且兜底**只影响本来 absInk=0 的空格**（真棋子 absInk 本来就多，不触发）——它在结构上就是"专门往空格里加墨"的。关掉它 → 90/90。
  - 结论：**它 "解决" 的问题是真实的，但解法把"这一格有一个白脸棋子"和"这一格是亮底空格"当成了同一种东西**。要留只能重写门控（例如只对整盘 `absInk` 中位≈0 且模板分有证据的格子；或者只对"有圆盘轮廓"的格子），不要按格触发。
- **能否独立移植 / 耦合**：源码上可连同 3 个数组一起摘（~70 行），但它是 `sampleCell` 内部对 `ink/redInk/darkInk/core*` 的后置改写，会污染 H3 的 Otsu 结果；不建议独立移植。
- **移植难度**：单函数内嵌块 + 3 个数组，约 **65–75 行**（搬注释另算）。
- **优先级**：**P0——不要原样移植**（当前唯一被实测证明"帮倒忙"的一段）。

### H5 白面检测 `faceR`（`L>=186 && rb>20`）

- **行号**：fork `sampleCell` 1177（`let faceN=0`）、1209（`if (L >= 186 && rb > 20) faceN++;`）、1237（`face += faceN*inv`）、1351（`faceR: face/denom`）。upstream 无。
- **解决什么问题 / 触发条件**：意图是识别"象牙白棋子脸"的亮度/色偏范围。**但全仓库没有任何消费者**：`recognizer.js` 里 `faceR` 只出现在返回值；`tools/bundle.js`、`classifyByColor`、`classifyByTemplate` 都没有读它。是一个纯诊断死字段。
- **能否独立移植 / 耦合**：无耦合（无消费者，也没有任何逻辑依赖）。
- **移植难度**：纯常量/加字段，约 **5 行**。
- **优先级**：**P4，不移植**（除非以后有人真的拿它做判据；到那时再按那个判据的需要重算阈值）。

### H6 dark 亮度阈值 `L<72` → `L<100`

- **行号**：upstream 1147（`patchN` 循环）、1209（`patch` 循环）；fork 1204、1274。
- **解决什么问题 / 触发条件**：把"暗像素"的口径从 L<72 放宽到 L<100，让 `darkR / darkInkR` 更容易累计。fork 里没有为这一个改动单独写的注释/事故记录；它和 H2 的非 lvOK 兜底（`darkR>=0.45` 判"有脸"、`darkR>=0.20` 判"有墨"）以及红黑判定（`redInkR > darkInkR*0.30`）有交互。phone1_dc 上可见影响：r0c0 `darkR` 0.335→0.404、r8c0 0→0.037、r0c0 `darkInkR` 0.373→0.404。没有观察到由此产生的错格，也没有找到它对应的真机失败记录（未验证）。风险：红子暗度边界附近的格子，`darkInkR` 增大可能把红判成黑（因为判色条件里分母变大了），没有实帧可证。
- **能否独立移植 / 耦合**：纯常量（2 处），但效果与颜色判据耦合；不能证明安全。
- **移植难度**：纯常量，2 个字面量。
- **优先级**：**P4，不移植**（未验证）。

### H7 `findPipRect` 按 `pts` 圈 ROI

- **行号**：upstream `findPipRect(pixels,w,h)` 2000–2039、`sampleAll` 1299 调用；fork `findPipRect(pixels,w,h,pts)` 2314–2396、`sampleAll` 1445 调用。
- **解决什么问题 / 触发条件**：纯性能。画中画浮窗的洋红边框只在棋盘区域附近可能出现，fork 用 90 个格点外接矩形外扩 `pad=max(24, ...)` 限定扫描范围，循环从 `sy0/sx0` 起。fork 注释给出 1284x2778 从约 89 万次采样降到约 33 万次/帧（B 级，未在本仓库计时）。识别结果不应变化；潜在风险：`pts` 明显偏离真实棋盘时 ROI 可能扫不到浮窗 → `pipRect=null`（漏检浮窗）。phone1_dc 上没有单独测它的耗时/结果。
- **能否独立移植 / 耦合**：单函数 + 一处调用，需要 `sampleAll` 把 `pts` 传进去。
- **移植难度**：单函数，约 **25 行**。
- **优先级**：**P4，暂不移植**（等真有帧率/耗时问题再做）。

### H8 `alignGridToOpening` 开局匹配滤波对齐

- **行号**：fork 2397–2623（函数本体，~227 行）、2626（导出）；fork `tools/bundle.js` 865–875（取 `startPieceMap()` 分 `opAl/emAl`、调用、accepted 时 `setCorners`）、898（accepted 则跳过 `refineGrid`）。upstream 无此函数、无调用。
- **解决什么问题 / 触发条件**：真机 2.1.57/58 日志记录——手动点四角天生 ±30px 误差（顶边带 35px 斜率），采样窗中心偏 20px+ 后 patch 只擦到棋子边缘，亮度只被拉低 20~30、仍落在空格区间 → 32 个子全判空（90 格 meanL 150~195、判有子=0，B 级）。`refineGrid` 的暖亮掩码在木色棋盘上整块命中，等于对噪声对齐，会把格点从棋子上拖走（B 级）。函数做法：用"标准开局 32 子"位置做匹配滤波，先经典平移/缩放粗扫，再坐标下降，最后四角独立微调；只有 `accepted`（`occHit>=18` 且比恒等网格提升 ≥150、欲提升 `emptyHit` 等门）才改角点。**只有标准开局（或接近开局）能凑出这个分布；中局/大厅不满足就什么都不改**（手机截图 phone1_dc 实测：`already=true, accepted=false`，71ms，角点不变，A 级）。
- **能否独立移植 / 耦合**：函数要依赖 `inkOtsuThreshold`（H3，其实可以内置简化阈值）、`bilinear`（两版都有）和 tracker 的开局位置表（两版都有 `startPieceMap`，但要确认 upstream tracker 的导出名是 `startPieceMap`）。**真正麻烦的是管线**：只搬函数不接线等于零；接线上游要改 `tools/bundle.js`/`dist/engine.js` 的 process 入口（采图 → `setCorners` 之前对齐、accepted 时覆盖四角并跳过 `refineGrid`）。这是"改 upstream 管线"，不在 recognizer 一个文件里。
- **移植难度**：需重构，函数 ~227 行 + 管线 ~20 行 ≈ **250 行**。
- **优先级**：**P3，按需**。只有真机上"手点四角偏差大 + 开局对齐"成为实际问题时才值得；当前 phone1_dc 真四角下是 no-op，帮不上中局帧；而且它解释不了 fork 84/90（同帧 accepted=false）。

### H9 `BOARD_PRIOR` 数值回调

- **行号**：upstream 475–479（`x0:0.065731 cw:0.108391 y0:0.277100 ch:0.048350`）；fork 485–496（`x0:0.0666 cw:0.1078 y0:0.2773 ch:0.0484`）。
- **解决什么问题 / 触发条件**：fork 注释说是回到 `lichengyang51/jjcheat` 从 5 张真机截图反解出的"原项目值"；它只是 `refineByPieces` 的搜索起点，后面还有三级搜索会收敛，数值差异 <0.1%。没有任何失败记录或验证表明这 4 个数有实质影响。
- **能否独立移植 / 耦合**：纯常量。
- **移植难度**：纯常量，4 个数 + 注释。
- **优先级**：**P4，不移植**（未验证，且上游原值本身也是同一来源的反解值）。

### N 非功能性差异（不单列优先级）

- upstream 1244–1254 vs fork 1367–1396：`sampleAll` 前面的注释块被换成「★ 2.1.96 真正的自动标定…」大段说明，但 fork 已删除自动标定（bundle 855 写明「2.1.96 自动标定已移除，四角一律来自手动四点标定」）。**残留注释与代码不符**，不要搬。
- upstream 1738 vs fork 2170：`return {...}` 换行，无功能变化。
- upstream 2041–2046 vs fork 2624–2627：fork 导出多一个 `alignGridToOpening`。
- 任务简报里列的 `inkCoreR / redInkCoreR / darkInkCoreR` 不是 fork 独有（见上文注）。

---

## 4. 优先级排序与处置建议

| 顺序 | 段 | 建议 | 理由（证据等级） |
| --- | --- | --- | --- |
| 0 | H4 自适应墨迹兜底 | **禁止原样移植**；若要保留必须重写门控（整盘零墨且有模板证据时才启用，不得按格触发） | A：phone1_dc 59/59 空格被染假墨，制造 r1c4/r8c4 两个误报；关掉后 fork classifyByColor 90/90 |
| 1 | H1 河带红/黑墨判据 | **若移植，先移这段**（~15–20 行） | B：2026-11-22 真机河沿两红兵丢失→非法着法；A：phone1_dc 河界中心 2 个 warmR 误报的根因 |
| 2 | H2 背景亮度模型 + H3 Otsu 墨迹阈值 | **同一批移植**（合计 ~125–135 行，需重构）；移植后必须在 phone1_dc 上复测 e2e 仍 90/90，并补 `inkOk=0` 的退化分支 | B：木色棋盘 81/90 误报、浅木色+黑字判有子=6、采样盘邻格细线致整盘判空（真机记录） |
| 3 | H8 alignGridToOpening | 暂不移植；等"手点四角偏差大 + 开局对齐"成为实际需求再连同管线一起做 | B（真机 32 子全判空）+ A（phone1 真四角 no-op） |
| 4 | H5 faceR / H6 dark 阈值 / H7 findPipRect ROI / H9 BOARD_PRIOR | 不移植 | H5 死字段；H6/H9 未验证；H7 纯性能（无需求） |

**明确回答验收问题**：

> **现在不用移植。** phone1_dc 上 upstream（redTh=0.20）已经 e2e 90/90；581 行硬化不是当前正确率的必要条件，其中 H4 还会主动制造误报（fork 同图 84/90，classifyByColor 也只有 88/90，而关掉 H4 是 90/90）。
> 若为了其它皮肤/光照提前加固，**先移植 H1，再整包移植 H2+H3（不含 H4）**；H8 按需；其余不动。
> **没有"必须先移植"的段**——当前所有可用真值帧上没有观察到 upstream 的 e2e 失败；上面的 B 级风险来自 fork 自己的真机记录，本仓库没有那些帧可以复现。

---

## 5. 未验证 / 需要后续实测的点

1. **另外 6 张图没有逐格真值**（phone4/5/7 连网格都未量），所以"换皮肤正确率"完全没有验证；本文所有"木色棋盘 81/90"等数字都是 fork 源码注释里的历史真机记录（B 级），不是本仓库实测。
2. **H2+H3 移植后的端到端数字**：本次只验证了 fork 源码在 phone1_dc 上的 `classifyByColor`（关 H4 后 90/90）；"upstream + H1/H2/H3"组合没有实际拼出来跑 e2e——要落地必须先做这个组合并在 7 张图上（至少 phone1 有真值）确认不退化。
3. **fork 84/90 的确切原因**：已知缩水来自 fork 的 end-to-end 流程，但逐帧定位没做（H8 在 phone1 真四角下 no-op，H4 只解释分类层的 2 个假阳；84 与 90 之间还有 4 格差异来自 dist/bundle 其它改动或后续合法化/校验门）。本次没有展开。
4. **H4 对"象牙白 L≈208"原场景是否真的有效**：没有那张真机帧，无法复现它声称的"32 子全丢"，只验证了它在浅色底上会误触发。
5. **H6 的 dark 阈值、H9 的 BOARD_PRIOR、H7 的性能收益**：均未在本仓库量测。
6. **H3 的 `inkOk=0` 分支**：fork 消费者没有检查 `inkOk`；空盘/满盘时的行为只是读代码推断（C 级）。

---

## 6. 复跑清单（只读，不改源码）

```powershell
cd E:\system\Desktop\xq2
# 完整 diff
git diff --no-index -- vendor/jjcheat/src/vision/recognizer.js vendor/oxmaner/src/vision/recognizer.js | Out-File -Encoding utf8 tools/tmp/harden/recog.diff
# 逐档诊断（档 1~4；末尾 align 段因 tracker 导出名会抛错，可忽略）
node tools/tmp/harden/diag-phone1.js
# 关键对照（内存里把 fork 的 H4 兜底关掉 → classifyByColor 90/90）：
#   见本文 1.3；替换点：fork recognizer.js 第 1300 行
#   `if (wantPatch && patchL && n > 0) {` → `if (false && wantPatch && patchL && n > 0) {`
```

（全文完）
