const fs = require('fs');
let ok = 0, fail = 0;
function rep(name, file, a, b) {
  let s = fs.readFileSync(file, 'utf8');
  if (!s.includes(a)) { console.log('MISS  ' + name); fail++; return; }
  fs.writeFileSync(file, s.replace(a, b));
  console.log('OK    ' + name);
  ok++;
}

const AD = 'E:/system/Desktop/xq2/app/src/main/java/com/xq/assist/AutoDriver.kt';
const FP = 'E:/system/Desktop/xq2/app/src/main/java/com/xq/assist/FloatPanel.kt';
const MA = 'E:/system/Desktop/xq2/app/src/main/java/com/xq/assist/MainActivity.kt';

// ---------- AutoDriver：引擎结果写进评分总线 ----------
rep('AD 引擎意见后写总线', AD,
`                                val pvCn = try { xq.Explain.pvChinese(fen, info.pv, 4).joinToString(" → ") } catch (t: Throwable) { "" }
                                LogFile.w(
                                    TAG,
                                    "引擎意见 $sc d\${info.depth} 用时\${info.elapsedMs}ms 主变\${if (pvCn.isEmpty()) info.pv.take(4).joinToString(" ") else pvCn}"
                                )
`,
`                                val pvCn = try { xq.Explain.pvChinese(fen, info.pv, 4).joinToString(" → ") } catch (t: Throwable) { "" }
                                LogFile.w(
                                    TAG,
                                    "引擎意见 $sc d\${info.depth} 用时\${info.elapsedMs}ms 主变\${if (pvCn.isEmpty()) info.pv.take(4).joinToString(" ") else pvCn}"
                                )
                                // 评分写进总线，浮窗上常驻显示。fen 的走子方就是我方，
                                // 所以 info 里的分数/杀棋要乘上「我方是不是红方」换成红方视角。
                                // 这一步零额外开销：分数是引擎本来就算出来的。
                                val sgn = if (mine == Pc.RED) 1 else -1
                                if (info.scoreCp == null && info.mateIn == null) {
                                    EvalBus.putUnknown(tag)
                                } else {
                                    EvalBus.put((info.scoreCp ?: 0) * sgn, info.mateIn?.let { it * sgn }, info.depth, tag)
                                }
`);

rep('AD 自研引擎兜底写总线', AD,
`                        if (r != null && r.move != 0) {
                            mv = r.move
                            src = "自研 d\${r.depth}"
                        }
`,
`                        if (r != null && r.move != 0) {
                            mv = r.move
                            src = "自研 d\${r.depth}"
                            // 自研引擎的 score 也是走子方视角；mateInMoves 恒为正，方向要看 score 的符号
                            val sgn = (if (r.score > 0) 1 else -1) * (if (mine == Pc.RED) 1 else -1)
                            EvalBus.put(
                                r.redScore(mine),
                                if (r.isMate) r.mateInMoves * sgn else null,
                                r.depth,
                                "自研"
                            )
                        }
`);

// 自动停掉时把评分清掉，免得下一局开头显示上一局的残局分数
rep('AD stop 清评分', AD,
`    fun stop() {
`,
`    fun stop() {
        EvalBus.clear()
`);

// ---------- FloatPanel：常驻评分行 ----------
rep('FP 字段', FP,
`    private var scroller: View? = null
`,
`    private var scroller: View? = null
    private var scoreTv: TextView? = null
`);

rep('FP 评分行', FP,
`        card.addView(titleRow)
        card.addView(sv)
`,
`        // 常驻评分行：自动下棋每一步的引擎结果都会写进 EvalBus，这里跟着刷新。
        // 放在标题行下面、正文上面 —— 正文可以收起，评分不会跟着藏起来。
        val sc = TextView(ctx).apply {
            setTextColor(Color.parseColor("#C8CCD0"))
            textSize = 11.5f
            tf?.let { setTypeface(it, Typeface.BOLD) }
            text = EvalBus.text
            setPadding(0, dp(3), 0, dp(1))
        }
        scoreTv = sc
        EvalBus.listener = { txt, cp, mate ->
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
        card.addView(titleRow)
        card.addView(sc)
        card.addView(sv)
`);

rep('FP hide 解绑', FP,
`    fun hide() {
`,
`    fun hide() {
        EvalBus.listener = null
        scoreTv = null
`);

// ---------- MainActivity：算分按钮也写总线 ----------
rep('MA 算分写总线', MA,
`            evalInfo = info
            evaluating = false
`,
`            evalInfo = info
            // 浮窗上那行常驻评分也一起刷新
            if (info != null) EvalBus.put(info.redCp, info.mateRed, info.depth, info.source)
            evaluating = false
`);

console.log('\n成功 ' + ok + ' / 失败 ' + fail);
