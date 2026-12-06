const fs = require('fs');
const FP = 'E:/system/Desktop/xq2/app/src/main/java/com/xq/assist/FloatPanel.kt';
let s = fs.readFileSync(FP, 'utf8');
let ok = 0, fail = 0;
function rep(name, a, b) {
  if (!s.includes(a)) { console.log('MISS  ' + name); fail++; return; }
  s = s.replace(a, b);
  console.log('OK    ' + name);
  ok++;
}

// 自动下棋时 EvalBus.put 是从引擎线程调用的，TextView 只能改主线程 —— 必须 post。
// （手动点「算分」是协程 Dispatchers.Default，也是后台线程，所以两条路都得走 post。）
rep('listener 改主线程',
`        EvalBus.listener = { txt, cp, mate ->
            sc.text = txt
            sc.setTextColor(
                when {
                    mate != null && mate > 0 -> Color.parseColor("#FF8A80")
                    mate != null && mate < 0 -> Color.parseColor("#8AB4FF")
                    cp >= 30 -> Color.parseColor("#FF8A80")
                    cp <= -30 -> Color.parseColor("#8AB4FF")
                    else -> Color.parseColor("#C8CCD0")
                }
            )
        }
`,
`        // EvalBus.put 可能来自引擎线程（自动下棋）或 Dispatchers.Default（点「算分」），
        // TextView 只能在主线程改，所以一律 post 过去。
        val ui = android.os.Handler(android.os.Looper.getMainLooper())
        EvalBus.listener = { txt, cp, mate ->
            ui.post {
                sc.text = txt
                sc.setTextColor(
                    when {
                        mate != null && mate > 0 -> Color.parseColor("#FF8A80")
                        mate != null && mate < 0 -> Color.parseColor("#8AB4FF")
                        cp >= 30 -> Color.parseColor("#FF8A80")
                        cp <= -30 -> Color.parseColor("#8AB4FF")
                        else -> Color.parseColor("#C8CCD0")
                    }
                )
            }
        }
`);

fs.writeFileSync(FP, s);
console.log('\n成功 ' + ok + ' / 失败 ' + fail);
