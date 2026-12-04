# 悬浮窗目标 · 进度（2026-12-04 收尾版）

目标：JJ 之上常驻可拖动半透明浮窗，实时显示着法+理由；启动 ≤2 次点击；UI 统一深色可读。

## 一、已完成并真机验证

| 项 | 状态 | 证据 |
|---|---|---|
| 浮窗常驻、可拖动 | ✅ | `input swipe` 后 `dumpsys` 里 mAttrs 从 (435,831) 变 (435,545) |
| 松手吸边 + 位置记忆 | ✅ | force-stop 重启后仍停在 (435,545) |
| 点一下收起/展开正文 | ✅ | 位移 <6dp 视为点击 |
| 不依赖无障碍显示浮窗 | ✅ | 纯 `TYPE_APPLICATION_OVERLAY`，无障碍关掉浮窗照样在 |
| UI 深色统一 + 去手写体 | ✅ | 主界面与浮窗都显式 `FontFamily(Font(R.font.xq_sans))`（等线），色板 #0F1115/#171A21/#FFD54F/#E8EAED |
| 浮窗三按钮（读屏/求招/自动） | ✅ | 跨应用可用，直接连 `AppCore.gc`，不依赖 Activity 存活 |
| 自动点掉 ColorOS「保持开启」提示 | ✅ | logcat `AutoTap: 按坐标点「保持开启」`；`dispatchGesture` 点节点中心，`performAction` 只作兜底（后者返回 true 但弹窗不关） |
| 抓屏时不挡棋盘 | ✅ | 读屏前 `FloatHost.pause()` 隐藏浮窗，回调里 `post{}` 回主线程恢复 |

关键坑（都已修）：
- `ACTION_DOWN` 必须 `return true`，否则收不到 MOVE，拖不动。
- 吸附只改 `WindowManager.LayoutParams` 不推给 WMS 等于没吸，`snap()` 后必须再 `updateViewLayout`。
- 在截图回调线程直接改 View 会抛 `Only the original thread that created a view hierarchy can touch its views`，必须 `post{}`。
- `force-stop` 会把 `enabled_accessibility_services` 清空（服务被判 crashed 后系统摘掉），每次装包后要重新 `settings put secure enabled_accessibility_services com.xq.assist/com.xq.assist.AutoTapService`。
- ColorOS 弹窗只在「无障碍被新开启且应用在前台」时出现，普通冷启动不弹；事件回调有时根本不送达，所以加了 700ms 轮询兜底。

## 二、读屏链路：通了，但识别准确率还不够

链路：无障碍 `takeScreenshot` → `BoardVision.read` → `GameController.loadFen` → 引擎 → `HintBus` → 浮窗。
真机跑通过一次完整结果（浮窗显示 `前炮退三 (h7h4) / 红方大优 (+37.9) / …`）。

识别质量实测（JJ 真机截图 `logs/v36.png`，人工核对基准局面）：

```
基准: RNBAKABNR/9/4C2C1/P1P1P1P1P/9/9/p1p1p1p1p/1c5c1/9/rnbakabnr w
识别: RNBAKABNR/9/4C2C1/P1P1P1P1P/9/9/p1p1P1p1p/1c5c1/9/nnbakabnn w
```

- 网格定位、红黑定色、炮/兵/仕/象 全部正确。
- 两处错：① 黑方底线两个「車」被读成「馬」（JJ 黑車与黑馬字形接近，模板区分不开）；② 第 6 行被红圈高亮的那颗黑卒被读成红兵（红色光圈把红度判据带偏）。
- 已加「底线约束」（0/9 行不可能是兵/炮，强制重判）并放到子力上限之后，效果是把错读从 `p` 改成 `n`，車/馬 仍未分开 → **根因是模板，不是逻辑**。

## 三、下一步（按性价比排序）

1. **重建 JJ 模板**：拿 `logs/v36.png` + 上面的基准 FEN，逐格裁 48×48 生成新的 `pieces.bin`（脚本 `vision/export_jj.py` 依赖 numpy/PIL，本机 python 没有 numpy、也没有 pip，需要改写成一个 Java 版工具，参考 `tools/RedProbe.java` 的读图方式）。
2. 高亮干扰：判色时排除「红色光圈」像素（只统计棋子盘内的暗像素，且要求 R-B 分布连续），或干脆在 JJ 设置里关掉落子高亮。
3. 自动落子：`AutoPlayer` 目前只在无障碍可用时点棋盘，坐标映射还没按 JJ 棋盘标定。

## 四、怎么用（当前版本）

1. 打开象棋助手 → 浮窗自动出现（右上）。
2. 进 JJ 对局 → 点浮窗「读屏」→ 浮窗显示着法与理由。
3. 想让它连续自动：点「自动」。免授权读（不占无障碍）走主界面的「免授权读」。

## 五、构建

```bash
export GRADLE_USER_HOME=E:\system\Desktop\xiangqi-assist\.gradlehome
MSYS_NO_PATHCONV=1 cmd.exe /c "dl\g\gradle-8.9\bin\gradle.bat --no-daemon :app:assembleRelease --console=plain -q"
adb install -r app/build/outputs/apk/release/app-release.apk
```
