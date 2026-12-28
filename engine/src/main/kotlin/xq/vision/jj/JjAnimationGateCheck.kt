package xq.vision.jj

import java.io.File
import javax.imageio.ImageIO

/** 合成色块自测；也可传入 [normalPng effectPng ...] 真机原帧逐张核对。 */
fun main(args: Array<String>) {
    val w = 1240
    val h = 2772
    val normal = IntArray(w * h) { 0xFFF0D090.toInt() }
    check(!JjAnimationGate.isCaptureEffect(normal, w, h)) { "普通暖色棋盘不得被当作动效" }
    for ((name, rgb, expect) in listOf(
        Triple("亮绿旋涡", 0x64E650, true),
        Triple("金橙吃字", 0xFAB43C, true),
        Triple("零散微光", 0x64E650, false)
    )) {
        val a = normal.copyOf()
        val n = if (expect) 20_000 else 100
        for (k in 0 until n) {
            val x = w / 4 + (k % 200)
            val y = h * 4 / 10 + k / 200
            a[y * w + x] = rgb or 0xFF000000.toInt()
        }
        check(JjAnimationGate.isCaptureEffect(a, w, h) == expect) { "$name 判定错误" }
    }
    if (args.isNotEmpty()) {
        for (spec in args) {
            val (tag, path) = spec.split('=', limit = 2).let { it[0] to it.drop(1).joinToString("=") }
            val img = ImageIO.read(File(path)) ?: error("读不到 $path")
            val a = IntArray(img.width * img.height)
            img.getRGB(0, 0, img.width, img.height, a, 0, img.width)
            val got = JjAnimationGate.isCaptureEffect(a, img.width, img.height)
            val want = tag == "effect"
            println("$tag ${File(path).name}: isCaptureEffect=$got（期望 $want）")
            check(got == want) { "真机帧动效门控不符：${File(path).name}" }
        }
    }
    println("JjAnimationGateCheck PASS 合成3项${if (args.isNotEmpty()) " + 真机${args.size}帧" else ""}")
}
