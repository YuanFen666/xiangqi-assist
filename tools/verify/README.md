# 交付回归集（tools/verify）

一条命令跑自动校验：

```powershell
$env:JAVA_HOME='C:\Program Files\Microsoft\jdk-21.0.13.21-hotspot'
$env:GRADLE_USER_HOME='E:\system\Desktop\xq-tools\gradle-home'
cd E:\system\Desktop\xq2
node tools\verify\run-regression.mjs
```

脚本会编译 `OfficialScoreCheck.java` / `FrameReplay.java`，再跑：每手安全审查、开局库、重复局面规则、官方评分口径、7 张标准帧的自动网格。输出在 `tools/verify/out/last-regression.log`（生成物不入库）。

## 诊断包与离线复算

手机上「导出诊断包」和每局自动归档（`files/diag_games/xq-game-*.zip`，留最近 5 份）都是同一种 zip：

- `report.txt`：版本、设备、标定状态和日志尾部；识别诊断含每格置信与原始码。
- `calibration.txt`：导出时的 `corners`（TL,TR,BR,BL 的屏幕像素 x,y）、`flipped`、我方颜色。
- `config/jj_templates.bin`：对局时学习到的模板；未学过时可能没有该条目。
- `jj_raw_diag/raw-*.png`：无损抓屏诊断帧，最多 4 张；`jj_fail_frames/` 最多 8 张。

把 zip 解压到一个目录，对其中一张 PNG 复算：

```powershell
java -Dfile.encoding=UTF-8 -cp "engine\build\classes\kotlin\main;tools\verify\out;<kotlin-stdlib.jar>" `
  FrameReplay "解压目录\jj_raw_diag\raw-xxx.png"
```

`FrameReplay` 会自动从 PNG 所在目录向上找 `config/jj_templates.bin` 和 `calibration.txt`；也可显式指定：

```powershell
FrameReplay frame.png --templates 解压目录\config\jj_templates.bin --corners 解压目录\calibration.txt
# 没有诊断包材料时，可给 8 个浮点或让算法自动定位
FrameReplay frame.png --corners "86.96,796.50,1152.45,796.40,1162.30,1963.53,76.98,1963.36"
FrameReplay frame.png --corners auto
```

输出依次是自动网格状态、实际使用的四角与模板数、整盘 `codes/grid`、引擎 `fen/rec/stable/valid/settled/flipped/mySide`、每格置信。加上 `--require-recognized` 或 `--expect-fen <前缀>` 时，不满足会返回退出码 3；普通回放只要求能解码和复算。注意必须带入对局当时的模板和四角，否则即使原始像素无损也可能与当时分类不同。

也可让总入口顺带回放一帧：`node tools\verify\run-regression.mjs --replay frame.png --templates ... --corners ... --require-recognized`。

## 自动校验内容

| 校验 | 内容 |
|---|---|
| `OfficialScoreCheck` | 12 个官方分数锚点正负号、±9999 封顶、杀棋/浮窗/胜率显示 |
| `MoveSafetyCheck` | 非法、自将、漏杀、被一步杀、捉子/反吃/拆保护暴露其他大子、避杀建议等 12 项 |
| `OpeningBookCheck` | 12 条开局主线、翻转、命中校验共 34 项 |
| `RepetitionCheck` | 长将/长捉/不误伤合法应将 |
| `JjAutoGridCheck` | `tools/tmp/emu/gt7.json` + 七张 RGBA 标准帧的自动定位和整盘识别（需要这些本机基准素材） |

`JjVerify` 是旧基线，包含已知过时的严格期望（目前 2/7 30/84），不作为通过门；新的自动网格基准是 7/7、630/630。
