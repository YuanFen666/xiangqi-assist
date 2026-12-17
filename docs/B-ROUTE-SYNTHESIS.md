# B 路线六路并行验证 · 汇总（2026-12-17）

派单：一条消息并发 6 个 subagent（统一 `wb2api / cn:deepseek-v4.1-flash`），全部离线、不连手机、不改源码。
产出：`docs/B-ROUTE-{QJS,GT7,ENGINE,HARDENING,XQ2-DIFF,2D3D}.md` 六份（git status 仅这 6 份被改，源码零改动）。

## 一句话结论

**B 路线（jjcheat 识别器 Kotlin 移植）已经接完并跑通，六路验证没有发现需要改源码的硬伤；真正待办的是真机侧三个 bug（判读不稳定自动停、预判等满 4.16s、误翻转/送车），不属于「换路线」问题。**

## 各路可行度表

| 路 | 问题 | 结论 | 关键实测 | 建议 |
|---|---|---|---|---|
| qjs2 | QuickJS 把 JS 引擎塞进 APK | 每步一次可行，每帧实时不可行 | 桌面 qjs-ng process 中位 2499ms（Node 128ms，19×）；learnBoard 2.68s；analyzeFen 592ms；AAR 仅 alpha13 可用（新版 minCompileSdk=37 > 35），APK +0.56MB | 不采用；识别层已有 Kotlin 原生实现 |
| gt7b | 7 图真值 + 网格 + upstream/fork 对比 | upstream 档2 学背景 **7/7 全 90/90**（0 假阳/假阴/颜色错）；fork 87–89（全是空点假阳） | 7 图全 2D（entropy 4.88–5.20）；`redTh: 0.20` 已在 `dist/engine.js:3806`；fork `recognizer.js:2188` 仍 0.012 | 保持 upstream；gt7.json 作回归基线 |
| engine2 | upstream JS 搜索引擎要不要进 APK | 不要，保留 Pikafish | Pikafish 真机日志 uciok 2 / readyok 72 / bestmove 48，零失败；JS `analyzeTop` 同 FEN 5 次 bestmove 跳（c9e7/g9e7）、depth 5–8；rows 分数符号反（`dist/engine.js:1520`）；坐标 rank 镜像 | JS 只留桌面校验，不进 APK |
| harden2 | fork 的 H4–H9 补丁要不要移 | **现在一段都不用移** | H4 在 7 图上给空格造假墨（档1 多 8–34 误报）；H5 死字段；H6 改 46–75 格 darkR 但成绩 0 变化；H7 仅性能 2.24×；H8 只对整体缩放生效；H9 无证据 | 等真机暗皮/缩放失败帧再说 |
| xq2diff2 | xq2 现有代码接 B 路线差多少 | **已接完**，任务书旧文件路径已不存在；`AutoReader.kt:312` 直接 `getPixels` → `JjVision.read`（IntArray 喂 `JjEngine.process:274`），Gradle 无 JS 依赖 | HEAD 8ea946c（0.3.14） | 无需迁移 |
| mode2d2 | 2D/3D 判别 + 标定/持久化/refine | 判别 10/10 全对；持久化存 531B（corners/frameW/frameH/bgModel）即可 | 特征 teal>0.10 / entropy>6.5 / white>0.08 / axis<0.36，≥2 票判 3D；7 图 2D 全 0 票、3 张 3D 帧 3–4 票；refine 在精确四点反被拒；learnBoard.ok 不能当真值判据 | 可作后续换皮肤/3D 储备，非当前必需 |

## 父抽验

- `vendor/verify7.js` 重跑：`classifyBoard 630/630`、`process.grid 630/630`。
- `vendor/jjcheat/dist/engine.js:3806` = `redTh: 0.20`；`vendor/jjcheat/src/vision/recognizer.js` 2171 行（与 harden2 报告一致）；fork 2627 行。
- `vendor/probe-redr-gap.js` 重跑：有子格 redR 上界 ≥0.254，下界 ≤0.101（0.20 落在间隔内）。
- 六份文档尺寸与结论标题逐份核对存在；git status 只有 `docs/B-ROUTE-*.md` 6 处修改。

## 下一步（与路线无关，属真机 bug）

1. 判读不稳定连续 8 次自动停：`AutoDriver.kt:413` 与「没找到棋盘」共用 `shotFail>=8` 阈值；`JjEngine.kt:327-345` 低置信格逐帧翻转 → `codesSettled` 永远 false。
2. 出招慢：`Ponder.await` 等整段 4.16s 搜完；verify 空窗 15s（`AutoDriver.kt:1629` fen==null 不计数）。
3. 误翻转/送车：12:45 `炮5进2` 点了没生效被翻转成等红方；FEN 后缀重复拼接（`AutoDriver.kt:893`）。
