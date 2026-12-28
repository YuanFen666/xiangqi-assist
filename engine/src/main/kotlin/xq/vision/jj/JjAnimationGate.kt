package xq.vision.jj

/**
 * JJ 吃子动效的廉价门控：吃子时棋盘中部会出现大面积高饱和绿龙旋涡或金橙色“吃”字。
 * 这些发光像素会盖住/染色多颗棋子，识别出的「合法盘面」也可能是假的；不能交给
 * AutoDriver 当暂定事实去做合法化、差分解题或 unexplained 计数。
 *
 * 只扫描棋盘内区，不按棋子格判断：动效会横跨数格并漂移。阈值来自 2026-12-27 真机
 * 1240×2772 原始帧：正常/仅有呼吸光晕的帧亮绿=0、强金橙=0；两张吃子帧分别约
 * 66,641 / 10,756（整棋盘区域全像素计数）。用相对坐标适配同比例分辨率，给足余量。
 * 这是“发现明显动效就等下一帧”的保守门控，不是对所有特效的全能识别；真正的
 * 安全底线仍是上层只接受 recognized 的稳定帧，暂定帧绝不升级为新基准。
 */
object JjAnimationGate {
    const val DETAIL = "吃子动效中"
    private const val MIN_GREEN = 1800
    private const val MIN_GOLD = 1600

    fun isCaptureEffect(px: IntArray, w: Int, h: Int): Boolean {
        if (w < 240 || h < 480 || px.size < w * h) return false
        val x0 = (w * 40L / 1000L).toInt()
        val x1 = (w * 960L / 1000L).toInt()
        val y0 = (h * 274L / 1000L).toInt()
        val y1 = (h * 722L / 1000L).toInt()
        var green = 0
        var gold = 0
        var y = y0
        while (y < y1 && green < MIN_GREEN && gold < MIN_GOLD) {
            val row = y * w
            var x = x0
            while (x < x1) {
                val p = px[row + x]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                // 亮绿龙身：绿远高于红/蓝。普通木色棋盘、红黑棋子和战场装饰不满足。
                if (g > 150 && g - r > 55 && g - b > 40) {
                    green++
                } else if (r > 235 && g > 150 && g < r - 12 && b < 100) {
                    // 金橙“吃”字：强红高绿低蓝；普通金色棋框的实测计数为 0。
                    gold++
                }
                x++
            }
            y++
        }
        return green >= MIN_GREEN || gold >= MIN_GOLD
    }
}
