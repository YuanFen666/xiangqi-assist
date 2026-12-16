# B 路线 7 图基线（gt7）

生成日期 2026-12-16｜口径：`vendor/cmp-vendors.js` 档2「学背景」（`learnBackground(emptyIdx)` + `classifyByColor`），`cellRadiusRatio=0.30`，分辨 1145×2560。
真值、网格、2D 判定落盘在 [`gt7.json`](../tools/tmp/emu/gt7.json)（7 张全部 `is2d:true`，均为正俯视 2D 棋盘，无 3D 视角）。

## 一句话结论

**7 图全部是 2D。upstream 最差成绩 32/90（phone4_ce / phone5_fb / phone7_94 三张木纹底），远低于 85/90；绿底 4 张为 88–89/90。fork 7 张稳定在 88–89/90，最差 88/90。**

upstream 在木纹三张崩掉的原因很单一：补丁后颜色全判对（颜色错 0），32 个有子格全部命中，但 **58 个空位全部被判成有子（假阳 58）**——识别器把木纹底色当成了棋子。绿底四张只剩每张 1 个格子的假阳（r4c4、r5c4 之一）。

## 网格（x0, dx, y0, dy）

| 图 | 棋盘底色 | 网格 | 依据 |
|---|---|---|---|
| phone1_dc | 绿 | 78, 123.5, 735, 118.3 | 公共上下文真网格（实测线位吻合） |
| phone2_e2 | 绿 | 78, 123.5, 735, 118.3 | 暗线检测吻合，沿用 phone1 |
| phone3_db | 绿 | 78, 123.5, 735, 118.3 | 同上 |
| phone6_e9 | 绿 | 78, 123.5, 735, 118.3 | 同上 |
| phone4_ce | 木纹 | 78, 123.6, 736.5, 119.9 | 逐条测横线：736/859/977/1095/1213/1333/1458/1573/1695/1819 |
| phone5_fb | 木纹 | 78, 123.6, 736.5, 119.9 | 同上 |
| phone7_94 | 木纹 | 78, 123.6, 736.5, 119.9 | 同上 |

> 木纹三张之前用 phone1 网格（y0=735,dy=118.3）时 90 格全被判有子，并不是网格错得离谱（差不到 2px），而是 upstream 在木纹底上把所有格子读成有子——换成实测网格后仍是 32/90(fp58)，说明病根不在网格。

## 7 张汇总表（cmp-vendors 档2，redTh=0.20）

| 图 | 2D/3D | 网格 | upstream 对/90 | fork 对/90 | 假阳格 (up/fork) | 假阴格 (up/fork) | 颜色错格 (up/fork) |
|---|---|---|---|---|---|---|---|
| phone1_dc | 2D | 78,123.5,735,118.3 | 88 | 88 | 2 / 2 | 0 / 0 | 0 / 0 |
| phone2_e2 | 2D | 78,123.5,735,118.3 | 89 | 89 | 1 / 1 | 0 / 0 | 0 / 0 |
| phone3_db | 2D | 78,123.5,735,118.3 | 89 | 89 | 1 / 1 | 0 / 0 | 0 / 0 |
| phone4_ce | 2D | 78,123.6,736.5,119.9 | **32** | 88 | 58 / 2 | 0 / 0 | 0 / 0 |
| phone5_fb | 2D | 78,123.6,736.5,119.9 | **32** | 88 | 58 / 2 | 0 / 0 | 0 / 0 |
| phone6_e9 | 2D | 78,123.5,735,118.3 | 89 | 88 | 1 / 2 | 0 / 0 | 0 / 0 |
| phone7_94 | 2D | 78,123.6,736.5,119.9 | **32** | 89 | 58 / 1 | 0 / 0 | 0 / 0 |

错格明细（同一格连续成立，假阳=真值空却判有子）：
- upstream 绿底：phone1 r4c4,r5c4；phone2 r5c4；phone3 r5c4；phone6 r5c4。木纹：全 58 个空位。
- fork：phone1 r1c4,r8c4；phone2 r8c4；phone3 r8c4；phone4 r1c4,r8c4；phone5 r1c4,r8c4；phone6 r1c4,r8c4；phone7 r8c4。

### 对照：不补 redTh 的原样 cmp-vendors（redTh=0.012）

任务里说「台架脚本已经处理好」并不准确：`cmp-vendors.js` require 的是 `src/vision/recognizer.js`，其中 `redTh` 仍是 0.012，没有用 dist 补丁。原样跑的结果：

| 图 | upstream 原样 对/90 (fp/fn/ce) | fork 对/90 (fp/fn/ce) |
|---|---|---|
| phone1_dc | 72/90 (2/0/16) | 88/90 (2/0/0) |
| phone2_e2 | 75/90 (1/0/14) | 89/90 (1/0/0) |
| phone3_db | 79/90 (1/0/10) | 89/90 (1/0/0) |
| phone4_ce | 16/90 (58/0/16) | 88/90 (2/0/0) |
| phone5_fb | 16/90 (58/0/16) | 88/90 (2/0/0) |
| phone6_e9 | 79/90 (1/0/10) | 88/90 (2/0/0) |
| phone7_94 | 16/90 (58/0/16) | 89/90 (1/0/0) |

补丁用不改源码的方式完成：内存 `Module._compile` 把 `dist/engine.js` 的 `redTh: 0.012,` 替换成 `redTh: 0.20,`；档2 比较用 `classifyByColor(stats,{redTh:0.20})`。fork 的 `redTh` 也是 0.012，但 fork 的 fork 档2 分数不随 0.012/0.20 变化（同样 88–89），说明 fork 的红/黑特征分离本来就够开。

## 附带：端到端 `process`（dist，redTh=0.20，两边均实测）

`setCorners → learnBoard → process`，看 `process` 返回的 `grid` 与 `fen`：

| 图 | upstream grid | upstream fen | fork grid | fork fen / skipReason |
|---|---|---|---|---|
| phone1_dc | 90/90 | 正确（FEN 十行全对） | 84/90 | "" / illegal |
| phone2_e2 | 90/90 | "" | 88/90 | "" / illegal |
| phone3_db | 90/90 | 正确 | — | 抛异常 `occCount is not defined` |
| phone4_ce | 49/90 | "" | 21/90 | "" / illegal |
| phone5_fb | 46/90 | "" | 48/90 | "" / illegal |
| phone6_e9 | 52/90 | "" | 47/90 | "" / illegal |
| phone7_94 | 41/90 | "" | 20/90 | "" / illegal |

端到端比单独识别器差一档（上游木纹 41–52，fork 更差且 fen 几乎全空）——上游在木纹上翻盘（flipped=1 / mySide=black）后 learnBoard 的模板/背景学偏了；fork 的 process 拒输出（illegal）是它的已知行为。**若拿端到端 fen 作为线上口径，7 张里只有 phone1 和 phone3 能给出正确 FEN，其余 5 张 fen 为空；识别器层面的 B 路线基线则应看去掉 redTh 色的档2 分数（上表）。**

## 结论

1. 全部 7 张都是 2D，没有 3D。
2. **upstream 最差 32/90**（木纹 3 张），**低于 85/90 的有 3 张（phone4/5/7）**；绿底 4 张 88–89/90。
3. fork 全部 88–89/90，最差 88（phone1/4/5/6），没有低于 85 的图；代价是中局帧 process 会 `fen=""` 拒输出。
4. 木纹底是 upstream 的硬伤：空位被读成有子（fp=58），根因在底色与棋子颜色/亮度的特征重叠，不是网格偏移。fork 的 581 行硬化解掉了这一点，但绿底上两边都各留 1–2 个固定格假阳（fork 是 r1c4/r8c4，upstream 是 r4c4/r5c4）。
