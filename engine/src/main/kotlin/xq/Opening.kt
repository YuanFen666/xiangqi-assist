package xq

/**
 * 开局流派顾问：识别对方摆的是什么流派，结合自己的阵型特征，推荐一个应对流派并说明理由。
 *
 * 判断全部基于「子落在哪个格子」，不依赖走子顺序——所以对手先手变招、走成变例，也能认出来。
 * 坐标系：row 0 是黑方底线，row 9 是红方底线；红方九宫 file 3..5 / row 7..9。
 */
object Opening {

    // ---- 局面查询 ----
    private fun sq(f: Int, r: Int) = r * 9 + f

    private fun typeAt(p: Position, f: Int, r: Int): Int = Pc.type(p.b[sq(f, r)])

    private fun sideAt(p: Position, f: Int, r: Int): Int =
        if (p.b[sq(f, r)] == 0) -1 else Pc.side(p.b[sq(f, r)])

    /** 把"红方坐标"映射到指定一方的坐标（黑方上下镜像） */
    private fun mirror(side: Int, r: Int) = if (side == 0) r else 9 - r

    private fun has(p: Position, side: Int, type: Int, f: Int, r: Int): Boolean =
        typeAt(p, f, mirror(side, r)) == type && sideAt(p, f, mirror(side, r)) == side

    // ---- 阶段判断 ----
    fun isOpening(p: Position): Boolean {
        var count = 0
        for (v in p.b) if (v != 0) count++
        // 大子基本没换 + 步数不多（用车马炮数量近似步数）
        var big = 0
        for (v in p.b) {
            if (v == 0) continue
            val t = Pc.type(v)
            if (t == Pc.R || t == Pc.N || t == Pc.C) big++
        }
        return count >= 26 && big >= 10
    }

    // ---- 邪门/冷门布局：特征是"出子顺序反常"，只能按结构认 ----
    fun detectExotic(p: Position, side: Int): String? {
        // 铁滑车：车先跑到自己二路的肋道（3/5 路），两只马还原封不动
        val rookRib = has(p, side, Pc.R, 3, 8) || has(p, side, Pc.R, 5, 8) ||
            has(p, side, Pc.R, 2, 7) || has(p, side, Pc.R, 6, 7)
        val horsesHome = has(p, side, Pc.N, 1, 9) && has(p, side, Pc.N, 7, 9)
        if (rookRib && horsesHome) return "铁滑车（车先行、马未动）"

        // 收集这一方的炮位置
        val cannons = ArrayList<Int>()
        for (r in 0 until 10) for (f in 0..8) {
            val rr = if (side == 0) r else 9 - r
            if (typeAt(p, f, rr) == Pc.C && sideAt(p, f, rr) == side) cannons.add(f)
        }
        if (cannons.size == 2) {
            // 鸳鸯炮：两炮挤在同一侧（都在 0..2 或都在 6..8 路）
            if ((cannons[0] <= 2 && cannons[1] <= 2) || (cannons[0] >= 6 && cannons[1] >= 6))
                return "鸳鸯炮（双炮同侧）"
        }
        // 龟背炮：炮退到自己底线（第 9 行）窝着
        for (f in 0..8) if (has(p, side, Pc.C, f, 9)) return "龟背炮（炮退底线）"

        // 边兵/九尾龟：边路兵先拱一步，中路兵没动
        if ((has(p, side, Pc.P, 0, 5) || has(p, side, Pc.P, 8, 5)) && !has(p, side, Pc.P, 4, 5))
            return "边兵（九尾龟一类）"

        return null
    }

    // ---- 识别一方已经摆出的流派 ----
    fun detect(p: Position, side: Int): String {
        detectExotic(p, side)?.let { return it }
        // 中炮：炮坐到中路（自己第九宫的竖线上）
        if (has(p, side, Pc.C, 4, 7)) {
            if (has(p, side, Pc.P, 4, 5) || has(p, side, Pc.P, 4, 4)) return "中炮（中兵已动）"
            return "中炮"
        }
        if (has(p, side, Pc.C, 3, 7) || has(p, side, Pc.C, 5, 7)) return "过宫炮"
        if (has(p, side, Pc.C, 3, 8) || has(p, side, Pc.C, 5, 8)) return "士角炮"
        if (has(p, side, Pc.C, 0, 7) || has(p, side, Pc.C, 8, 7)) return "边炮"
        if (has(p, side, Pc.B, 4, 7)) return "飞相局"
        if (has(p, side, Pc.P, 2, 5) || has(p, side, Pc.P, 6, 5)) return "仙人指路"
        if (has(p, side, Pc.N, 6, 7) || has(p, side, Pc.N, 2, 7)) return "起马局"
        return "未成形（还在出子）"
    }

    // ---- 我方阵型特征（用于挑应对，也用于讲理由）----
    private fun features(p: Position, side: Int): Map<String, Boolean> = mapOf(
        "leftHorseUp" to (has(p, side, Pc.N, 2, 7) || has(p, side, Pc.N, 2, 8)),
        "rightHorseUp" to (has(p, side, Pc.N, 6, 7) || has(p, side, Pc.N, 6, 8)),
        "centerPawnUp" to has(p, side, Pc.P, 4, 5),
        "sidePawnUpL" to has(p, side, Pc.P, 2, 5),
        "sidePawnUpR" to has(p, side, Pc.P, 6, 5),
        "cannonCenter" to has(p, side, Pc.C, 4, 7),
        "rookOutL" to (has(p, side, Pc.R, 1, 7) || has(p, side, Pc.R, 1, 6)),
        "rookOutR" to (has(p, side, Pc.R, 7, 7) || has(p, side, Pc.R, 7, 6)),
        "elephantCenter" to has(p, side, Pc.B, 4, 7)
    )

    data class Advice(
        val phase: String,
        val opponentSystem: String,
        val system: String,
        val plan: String,
        val reasons: List<String>,
        val caution: String
    )

    /** 给我方（p.side）的开局建议 */
    fun advise(p: Position): Advice? {
        if (!isOpening(p)) return null
        val me = p.side
        val foe = 1 - me
        val foeSys = detect(p, foe)
        val mySys = detect(p, me)
        val f = features(p, me)

        var system = ""
        var plan = ""
        var caution = ""
        val reasons = ArrayList<String>(4)

        when {
            foeSys.startsWith("中炮") -> {
                val foeCenterPawnUp = foeSys.contains("中兵已动")
                system = if (foeCenterPawnUp) "屏风马（双马守中卒，硬扛中路）" else "屏风马 / 顺炮二选一"
                plan = if (foeCenterPawnUp)
                    "对方中兵已经顶上来，中路是主战场：双马屯中、车守要道，先稳住中路再从左翼找机会。"
                else
                    "对方中炮还没压上来：想稳就屏风马（马8进7、马2进3、卒7进1），想抢先手就顺炮（炮8平5）对攻。"
                reasons.add("对方把炮架到中路，随时可能炮打中兵、马盘头——你的中路必须先有子力顶住。")
                if (foeCenterPawnUp) reasons.add("对方中兵已过河线，中路过窄，不能跟他硬兑中路，只能两翼牵制。")
                reasons.add("屏风马的价值：双马连环护住中卒，对方的炮就没有落点，攻不动就得先出车，节奏回到你手里。")
                caution = "屏风马最怕对方「中炮盘头马」硬冲，走到中局前一定要把一只车提到直线上。"
            }
            foeSys == "飞相局" -> {
                system = "中炮（炮8平5）抢先手"
                plan = "对方飞相是稳守思路（相保中卒、留后手），你直接架中炮把他的相路堵死，逼他先应付中路。"
                reasons.add("飞相局的核心是「先固后攻」，你要做的是不给他从容布阵的时间。")
                reasons.add("中炮压住中路后，他的相被自己的中卒挡着，等于白飞一步。")
                caution = "架中炮后要防他「反宫马」反扑，注意自己的左马别落单。"
            }
            foeSys == "仙人指路" -> {
                system = "卒底炮（炮2平3）或对兵"
                plan = "对方挺兵是试探，你直接用炮顶住他的兵线，把主动权抢回来。"
                reasons.add("仙人指路的意图是让兵先过河、后面再定阵型，你不顶住，他就会按自己的剧本摆。")
                reasons.add("卒底炮之后他的三路兵动不了，车马出不来，你的出子速度快一步。")
                caution = "如果他改走「兵七进一」想弃兵抢先，别贪吃，先出车。"
            }
            foeSys == "起马局" -> {
                system = "挺卒（卒7进1）先占实地，或中炮"
                plan = "对方先上马，你就先挺卒：卒过河顶住他的马，同时给自己马让路。"
                reasons.add("起马局最怕对方用卒顶马——马被卒顶住就等于少一个子。")
                reasons.add("先挺卒还能顺手把车路打开，出子速度不吃亏。")
                caution = "别为了保这个卒过早兑子，开局兑子等于帮对方简化。"
            }
            foeSys == "过宫炮" || foeSys == "士角炮" -> {
                system = "中炮（炮8平5）"
                plan = "对方炮在侧翼，中路是空的：直接架中炮，把主战场摆在他最薄的地方。"
                reasons.add("过宫炮/士角炮的子力偏一侧，中路防守薄，中炮正好打这个空档。")
                reasons.add("对方炮离开中路后，你的中兵可以放心推进，形成中路压制。")
                caution = "注意他的炮随时可能过河打你的马，中炮架起来后先把马跳活。"
            }
            foeSys.startsWith("铁滑车") -> {
                system = "稳守反击：屏风马 + 快速出动，不吃他的诱饵"
                plan = "铁滑车是「车先出、马未动」的野路子，目的是用车早早压住你的肋道抢速度；你不必跟着他抢，把中卒和马补好，他的车反而会变成孤军。"
                reasons.add("他的马没动、车先出，侧翼和后防都是空的——这是典型的「先快后慢」，撑过前十步他就没后劲。")
                reasons.add("他的车到了肋道却没有马配合，等于把你的中兵当靶子却打不着，你可以放心拱中兵。")
                caution = "别用马去顶他的车，也别贪吃他的边卒；稳一步他就自己乱。"
            }
            foeSys.startsWith("鸳鸯炮") -> {
                system = "中炮 + 正常出子，专打另一侧"
                plan = "双炮挤在一边，另一侧就是真空；你架中炮、把车提到他炮少的那条线上，直接冲他的空档。"
                reasons.add("两只炮在同一侧，横向覆盖只剩一半，另一侧的底线和肋道没人管。")
                reasons.add("炮挤在一起还容易互相挡路，他想调回来要多花两步——这两步就是你的先手。")
                caution = "小心他弃子诱你上钩（鸳鸯炮常配弃马陷车），吃子前先看有没有炮打底线的杀。"
            }
            foeSys.startsWith("龟背炮") -> {
                system = "中炮压中路，别管他的怪炮"
                plan = "炮退回底线是放弃进攻的走法，你正常架中炮推进，把优势换成实空。"
                reasons.add("炮在自己底线只能守不能攻，等于白让一个攻击子。")
                reasons.add("这种布局怕的就是中路被压死，你越早架中炮越好。")
                caution = "防他突然炮打中兵抽将，中炮架起来后先把马跳活。"
            }
            foeSys.startsWith("边兵") -> {
                system = "中炮（直接抢中路）"
                plan = "他拱边兵是想从边线做文章，中路等于让给你；中炮一架，主动权全在你手里。"
                reasons.add("边兵推进慢，等价于白走一步，中路完全空着。")
                reasons.add("中炮之后还能顺势挺中兵，把他的边线攻势彻底封死。")
                caution = "边线别留空档给他车炮配合，注意自己的边相。"
            }
            else -> {
                system = "中炮（炮二平五）或仙人指路"
                plan = "对方还没定型：想主动就架中炮，想试探就先挺兵看他怎么应。"
                reasons.add("开局阶段谁的阵型先定型，谁就先暴露意图——先走一步能逼他表态的棋。")
                reasons.add("中炮是最主流的选择：主动权在自己手里，后续可以转屏风马、盘头马多种变化。")
                caution = "别一上来就把两只炮都架上去，留一只做后手。"
            }
        }

        // 根据自己阵型的实际情况补一条针对性理由
        if (mySys.startsWith("中炮") && system.contains("屏风马")) {
            reasons.add("你已经架了中炮，再走屏风马就是「中炮屏风马」，攻守兼备，是最常见的正着。")
        }
        if (f["leftHorseUp"] == true && f["rightHorseUp"] == true) {
            reasons.add("你的双马已经出动，出子速度领先——这时候要抢的是「先手」，不要急着兑子。")
        }
        if (f["rookOutL"] != true && f["rookOutR"] != true) {
            reasons.add("你的车还没出来，任何开局计划的第一步都该是「通车道」。")
        }

        return Advice(
            phase = "开局", opponentSystem = foeSys, system = system, plan = plan,
            reasons = reasons.take(4), caution = caution
        )
    }

    fun format(a: Advice?): String {
        if (a == null) return "已经过了开局阶段，按中局思路走。"
        val sb = StringBuilder()
        sb.append("对方流派：").append(a.opponentSystem).append('\n')
        sb.append("推荐应对：").append(a.system).append('\n')
        sb.append("思路：").append(a.plan).append('\n')
        sb.append("理由：\n")
        for (r in a.reasons) sb.append("  · ").append(r).append('\n')
        sb.append("注意：").append(a.caution)
        return sb.toString()
    }
}
