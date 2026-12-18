# 象棋助手 (Xiangqi Assist)

安卓端中国象棋 AI 助手：**离线**跑棋力引擎，给出最优着法并用中文讲清理由。

> 面向 JJ 象棋等平台的残局/对弈场景：摆好局面 → 点一下 → 悬浮窗告诉你走哪步、为什么。

## 现在能做什么

- **求招**：内置 Pikafish（NNUE 权重，arm64），18 层深度通常几十毫秒，杀棋直接报「N 步内绝杀」
- **讲招**：最优着法 / 评估分 / 双方主变 / 对手意图（绝杀·将军·吃子·双重威胁）/ 一句话结论
- **摆盘**：自绘棋盘，点选走子，支持悔棋、清盘、思考时间调节
- **悬浮窗**：建议与理由可浮在别的应用上方，边下边看
- **完全离线**：不申请 INTERNET 权限，引擎与权重都打包在 APK 里

## 结构

```
engine/   纯 Kotlin/JVM：棋盘、规则、Alpha-Beta 搜索、评估、中文记谱、UCI 客户端、意图分析
          （不依赖 Android，可直接 java -cp engine.jar xq.CliKt "<FEN>" 在电脑上跑）
app/      Android 端：Compose 界面、棋盘画布、悬浮窗服务、PikafishHost
vision/   读盘脚本（Python）：从截图识别棋盘与棋子
scripts/  构建辅助脚本
```

## 构建

```powershell
# 1. 引擎二进制与权重（约 53MB，不入库）
powershell -ExecutionPolicy Bypass -File scripts\fetch-engine.ps1

# 2. 打包
gradle :app:assembleDebug
# 产物 app/build/outputs/apk/debug/app-debug.apk
```

需要 JDK 17+、Android SDK（platform 35 / build-tools 35.0.0）。

## 在电脑上直接跑引擎

```bash
java -cp "engine/build/libs/engine.jar;<kotlin-stdlib>" xq.CliKt "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w" --pik=pikafish.exe
```

自研引擎的 perft 校验值为 44 / 1920 / 79666 / 3290240。

## 更新

发布走 GitHub Releases：打 tag → 上传 APK → 应用内「检查更新」比对版本号，下载后校验 SHA-256 再调用系统安装器，同签名覆盖安装，本地数据保留。

## 版本

- **v0.3.29（正式版）** 真机自动对弈稳定版：自动定位/模板学习、透视棋盘识别、动画残影快速重读、落点认错兵种按合法着法还原、旧帧误翻轮次修复、对手落子后预判提速与终局自动停手。Android 8.0+ / arm64-v8a，安装包见 [Releases](https://github.com/YuanFen666/xiangqi-assist/releases/latest)
- **v0.3.3** 开局库用电脑版 Pikafish 离线预热：3,260 个局面里 3260 个换成了真实搜索结果（深度分布 d24:73 d20:3187），其余 0 个仍是棋谱统计着法；预判改成双引擎实例并行（0 号 6 线程专管真搜、1 号 2 线程专管预判），两个候选同时搜
- **v0.3.2** 开局库随 APK 一起发布（`assets/poscache.txt`，装完即用，不必 `adb push`）；开局库着法质量复核后把收录门槛从「≥3 个文件走过」提到「≥8 个文件走过」，20,000 条缩到 3,260 条，可疑着法清零；预判深度闸门放宽 2 层 + MultiPV 时间重分配；新增「算分」功能（局面评分 / 红方胜率 / 最好三步）
- **v0.3.1** 开局库：从 5112 局棋谱（[zhengguozi/chess_book](https://github.com/zhengguozi/chess_book)，8557 个 XQF 中筛出标准开局的）生成局面→着法，命中即落子、零引擎时间；`PosCache` 改读应用外部私有目录，开局库可以用 `adb push` 直接换
- **v0.3** 预判（ponder）双候选 + 预判深度闸门；局面缓存（`poscache.txt`，可由棋谱离线预热）；同色换子识别错直接还原；读屏提速与浮窗遮挡修复；出招改中文记谱；用电脑算棋开关
- **v0.2** 接入 Pikafish NNUE；讲招改为引擎主变回放；对手意图分析
- **v0.1** 自研 Alpha-Beta 引擎 + 中文讲招 + 悬浮窗
