# 新对话第一句话怎么发

> **总纲（2026-12-10 13:10 主人拍板）：一切测试和结论以手机真机是否可行为准，模拟器结果不能当结论。**
> 活例子：Pikafish 曾因模拟器「进程秒退」被误判不可用，真机 `live_r23_base.log:636-670` 实测
> uciok/readyok/37 条 bestmove/0 次退回自研引擎 —— 真机完全可用，不替换。


三种发法，按你的新对话能不能读 `E:\` 盘选。

---

## ⭐ 方式 A：一句话（推荐）

新对话如果是**本机 DSH 会话**（能读 `E:\system\Desktop\xq2\docs\` 下的文件），第一条消息**只需要发这一段**，让它自己去读文件。最省事，也不会因为文件太大复制出错：

```
接着干 E:\system\Desktop\xq2（JJ象棋手机助手）。先读 E:\system\Desktop\xq2\docs\B-ROUTE-PREP.md 第 10 节和 E:\system\Desktop\xq2\docs\B-ROUTE-PROMPT.md，严格按里面的方案派 6 路 subagent 并行验证：一条消息 6 个 subagent 并发（模型分工：前端界面层用 provider "wb2api" + model "cn:minimax-m4"，后端识别/引擎/驱动层用 provider "wb2api" + model "cn:deepseek-v4.1-flash"；六路离线验证全属后端 ⇒ 统一 cn:deepseek-v4.1-flash），父智能体自己安排收回、抽验。六路都不需要连手机。先验证各路线能不能走通，别急着改源码。全程中文白话汇报。
```

**为什么这样就行**：`B-ROUTE-PREP.md` 第 10 节里有 6 路 prompt 原文（10.3）、公共上下文（10.2）、抽验规则（10.4）、手机依赖矩阵（10.6）、**Pikafish 真机可用、JS 引擎只当补充（10.0）**、备选两批方案（10.7），新对话读了就能直接开干，不用你再贴一遍。

---

## 方式 B：贴六路速览（新对话读文件不听话时用）

如果怕新对话不读文件，把这段也贴进去（仍然不用贴大文件）：

```
接着干 E:\system\Desktop\xq2（JJ象棋手机助手）。先读 E:\system\Desktop\xq2\docs\B-ROUTE-PREP.md 第 10 节和 B-ROUTE-PROMPT.md。

现在派 6 路 subagent 并行验证，一条消息里全部发出去，不要一个个派。每路传 provider: "wb2api" + model：六路全是后端分析 ⇒ 统一 model: "cn:deepseek-v4.1-flash"（前端界面层的活用 cn:minimax-m4）。provider 和 model 一起传，别只传 reasoning_effort（会直接报错）：

1. qjs      —— QuickJS 嵌 vendor/jjcheat/dist/engine.js 能不能成？13.7MB 像素怎么传？耗时量级？ → docs/B-ROUTE-QJS.md
2. gt7      —— 补另 6 张截图的棋盘真值和网格，量出 upstream 7 张各多少分 → docs/B-ROUTE-GT7.md + tools/tmp/emu/gt7.json
3. engine   —— upstream 自带 analyzeTop 有没有增量价值？Pikafish 真机已可用（37 手），不替换 → docs/B-ROUTE-ENGINE.md
4. harden   —— Oxmaner 多出的 581 行硬化逐段拆开，哪些值得移植 → docs/B-ROUTE-HARDENING.md
5. xq2diff  —— AutoReader/FloatPanel/ClockJudge 怎么接 B 路线，逐文件改造清单 → docs/B-ROUTE-XQ2-DIFF.md
6. mode2d   —— 怎么便宜地判 JJ象棋 2D/3D，四点标定 + refine 兜底怎么写 → docs/B-ROUTE-2D3D.md

六路互不依赖、都不需要连手机、写作用域互不重叠。父智能体收回后必须自己抽验关键证据，不许直接转述子代理结论，最后 git status 核对越界。全程中文白话汇报。
```

---

## 方式 C：整段复制完整提示词（新对话读不了 E: 盘时用）

打开 `E:\system\Desktop\xq2\docs\B-ROUTE-PROMPT-FULL.md`，把里面**从 `接着干` 开始到最后一个 `-` 结尾的整个代码块**全部复制到新对话第一条消息（约 29KB，包含所有背景、证据、台架、六路方案、引用文件清单）。

⚠ 这个文件 29KB，复制时容易漏行；能读盘就优先用方式 A。

---

## 发完之后父智能体应该先做什么（核对清单）

新对话收到第一句话后，父智能体应该按这个顺序：

1. 读 `B-ROUTE-PREP.md` 第 10 节（尤其 10.2 公共上下文、10.3 六路 prompt、§10.0 Pikafish 真机可用、JS 只当补充）
2. 用**一条消息**发 6 个 `subagent` 调用（不是 6 条消息）
3. 等 6 路完成通知，每路抽验至少 1 条证据
4. `git status` 核对写作用域
6. 自己跑一遍总闸门：
   - `node vendor/probe-upstream-e2e.js tools/tmp/emu/phone1_dc.rgba 1145 2560 78 123.5 735 118.3 "<真值>"` → 必须还是 90/90
   - `vendor/jjcheat/dist/engine.js:3717` 的 `redTh` 必须还是 `0.20`
   - `node vendor/probe-redr-gap.js` → 分界下界 ≤ 0.087、上界 ≥ 0.43
6. 合成一张「路线可行度表」，再决定下一步动哪块源码

**手机不用插。** 六路全是离线的（Pikafish 真机已可用、不替换，`engine` 路纯 Node 跑 `analyzeTop` 即可，无需对拍）。
但按总纲，六路结论只是「路线可行性」，要让结论算数，最终必须连手机真机验收（见 `B-ROUTE-PREP.md` 10.6 末）。
