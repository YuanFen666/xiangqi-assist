// 浮窗卡片改成固定高度：内容变长只在正文里滚，卡片本身不许长高
const fs = require('fs');
const p = 'app/src/main/java/com/xq/assist/FloatPanel.kt';
let s = fs.readFileSync(p, 'utf8');
const before = s.length;
let ok = 0, miss = [];

function rep(name, from, to) {
  const i = s.indexOf(from);
  if (i < 0) { miss.push(name); return; }
  if (s.indexOf(from, i + 1) >= 0) { miss.push(name + '(多处)'); return; }
  s = s.slice(0, i) + to + s.slice(i + from.length);
  ok++;
}

// F1 字段
rep('F1',
`    private var collapsed: Boolean = false`,
`    private var collapsed: Boolean = false
    // 卡片高度固定成两档（收起 / 展开），内容长短不再影响它
    private var cardHCollapsed = 0
    private var cardHExpanded = 0`);

// F2 常量
rep('F2',
`        val cardW = dp(186)`,
`        val cardW = dp(186)
        // 卡片高度固定：内容变长只能在正文里滚动，卡片本身不许长高。
        // 以前窗口高度是 WRAP_CONTENT，评分行一换行、支招主变一长，卡片就往下长；
        // 浮窗被挪到棋盘附近时（结算页 moveToTop，或用户自己拖上去），长出来的那截正好压在棋盘上，
        // 抓屏会把浮窗连同被盖住的棋子一起拍进去 —— 18:35 实测黑炮 (0,8) 就是这么丢的。
        cardHCollapsed = dp(106)
        cardHExpanded = dp(206)`);

// F3 标题不换行
rep('F3',
`            text = "象棋助手"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)`,
`            text = "象棋助手"
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)`);

// F4 评分行最多两行，超出省略号 —— 固定高度的前提
rep('F4',
`            text = EvalBus.text
            setPadding(0, dp(3), 0, dp(1))`,
`            text = EvalBus.text
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(3), 0, dp(1))`);

// F5 正文用权重吃掉剩余高度
rep('F5',
`        val sv = MaxScrollView(ctx, dp(112)).apply {
            addView(b)
            isVerticalScrollBarEnabled = true
            visibility = if (collapsed) View.GONE else View.VISIBLE
        }`,
`        val sv = MaxScrollView(ctx, dp(112)).apply {
            addView(b)
            isVerticalScrollBarEnabled = true
            visibility = if (collapsed) View.GONE else View.VISIBLE
            // 权重吃掉卡片剩下的高度：卡片固定高，正文再长也只在里面滚
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }`);

// F6 默认位置按固定高度算
rep('F6',
`        val defY = (dm.heightPixels - (172 * dm.density).toInt()).coerceAtLeast(0)`,
`        val defY = (dm.heightPixels - cardHCollapsed - (2 * dm.density).toInt()).coerceAtLeast(0)`);

// F7 窗口高度固定
rep('F7',
`        val lp = WindowManager.LayoutParams(
            cardW,
            WindowManager.LayoutParams.WRAP_CONTENT,`,
`        val lp = WindowManager.LayoutParams(
            cardW,
            if (collapsed) cardHCollapsed else cardHExpanded,`);

// F8 snap 用固定高度
rep('F8',
`        val h = v.height.takeIf { it > 0 } ?: (120 * ctx.resources.displayMetrics.density).toInt()
        lp.y = lp.y.coerceIn(0, (screenH - h).coerceAtLeast(0))`,
`        val h = if (collapsed) cardHCollapsed else cardHExpanded
        lp.y = lp.y.coerceIn(0, (screenH - h).coerceAtLeast(0))`);

// F9 moveToTop 先收起
rep('F9',
`    fun moveToTop() {
        val r = root ?: return
        r.post {
            try {
                val lp = r.layoutParams as? WindowManager.LayoutParams ?: return@post
                val dm = ctx.resources.displayMetrics
                lp.y = (110 * dm.density).toInt()
                wm.updateViewLayout(r, lp)
                refreshRect(r)
            } catch (e: Exception) {
            }
        }
    }`,
`    fun moveToTop() {
        val r = root ?: return
        // 先收起：收起后的固定高度才放得进棋盘上沿以上那一条，
        // 展开着挪上去（206dp）底部会压到棋盘上沿以下。
        if (!collapsed) setCollapsed(true)
        r.post {
            try {
                val lp = r.layoutParams as? WindowManager.LayoutParams ?: return@post
                val dm = ctx.resources.displayMetrics
                lp.height = cardHCollapsed
                lp.y = (110 * dm.density).toInt()
                wm.updateViewLayout(r, lp)
                refreshRect(r)
            } catch (e: Exception) {
            }
        }
    }`);

// F10 moveToBottom 用固定高度
rep('F10',
`                val h = (172 * dm.density).toInt()`,
`                val h = if (collapsed) cardHCollapsed else cardHExpanded`);

// F11 setCollapsed 同步改窗口高度
rep('F11',
`    fun setCollapsed(v: Boolean) {
        collapsed = v
        val r = root ?: return
        r.post {
            scroller?.visibility = if (v) View.GONE else View.VISIBLE
            toggle?.text = if (v) "展开" else "收起"
            prefs.edit().putBoolean("collapsed", v).apply()
            refreshRect(r)
        }
    }`,
`    fun setCollapsed(v: Boolean) {
        collapsed = v
        val r = root ?: return
        r.post {
            scroller?.visibility = if (v) View.GONE else View.VISIBLE
            toggle?.text = if (v) "展开" else "收起"
            prefs.edit().putBoolean("collapsed", v).apply()
            // 卡片高度跟着状态切（收起 106dp / 展开 206dp），内容长短不再影响它；
            // 顺带把 y 夹回屏幕内，免得展开后整排按钮掉到屏幕底边以下。
            try {
                val lp = r.layoutParams as? WindowManager.LayoutParams
                if (lp != null) {
                    val h = if (v) cardHCollapsed else cardHExpanded
                    val dm = ctx.resources.displayMetrics
                    lp.height = h
                    lp.y = lp.y.coerceIn(0, (dm.heightPixels - h).coerceAtLeast(0))
                    wm.updateViewLayout(r, lp)
                }
            } catch (e: Exception) {
            }
            refreshRect(r)
        }
    }`);

if (miss.length) {
  console.log('MISS: ' + miss.join(', '));
  console.log('已成功 ' + ok + ' 处，但有失败，不写盘');
  process.exit(1);
}
fs.writeFileSync(p, s);
console.log('全部 ' + ok + ' 处替换成功，' + before + ' -> ' + s.length + ' 字节');
