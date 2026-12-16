// 从 vendor/jjcheat/src/vision/templates.js 生成 Kotlin 模板数据文件
// 输出 engine/src/main/kotlin/xq/vision/jj/JjTemplates.kt
// 每个实例 216 字节（w[72] r[72] i[72]），按 ITEMS 顺序拼接后 Base64；解包时按位展开成 576 长度的 0/1 FloatArray。
const fs = require('fs');
const path = require('path');
const t = require('../vendor/jjcheat/src/vision/templates.js');

const items = t.ITEMS;
const buf = Buffer.alloc(items.length * 216);
items.forEach((it, i) => {
  const base = i * 216;
  for (let b = 0; b < 72; b++) {
    buf[base + b] = it.w[b] & 255;
    buf[base + 72 + b] = it.r[b] & 255;
    buf[base + 144 + b] = it.i[b] & 255;
  }
});
const b64 = buf.toString('base64');
const keys = items.map(it => `"${it.key}"`).join(', ');

const kt = `package xq.vision.jj

import java.util.Base64

/**
 * 自动生成：node tools/gen-jj-templates.js，不要手改。
 * 来源 vendor/jjcheat/src/vision/templates.js：86 个模板实例，每个 24x24 三通道位图（w 暖色面 / r 红面 / i 墨迹）。
 * 每实例 216 字节：w[72] r[72] i[72]，按 KEYS 顺序拼接后 Base64；解包按位展开（bit j of byte b -> pixel b*8+j）。
 */
object JjTemplates {
    const val PW = 24
    const val N = PW * PW

    val KEYS: Array<String> = arrayOf(${keys})

    private const val DATA_B64 = "${b64}"

    class Inst(val key: String, val w: FloatArray, val r: FloatArray, val i: FloatArray)

    /** 按 KEYS 顺序的 86 个实例（未归一化，原始 0/1） */
    val ITEMS: List<Inst> by lazy {
        val raw = Base64.getDecoder().decode(DATA_B64)
        val out = ArrayList<Inst>(KEYS.size)
        for (idx in KEYS.indices) {
            val base = idx * 216
            val w = FloatArray(N)
            val r = FloatArray(N)
            val i = FloatArray(N)
            for (b in 0 until 72) {
                val vw = raw[base + b].toInt() and 0xFF
                val vr = raw[base + 72 + b].toInt() and 0xFF
                val vi = raw[base + 144 + b].toInt() and 0xFF
                for (j in 0 until 8) {
                    val p = b * 8 + j
                    w[p] = if (((vw shr j) and 1) != 0) 1f else 0f
                    r[p] = if (((vr shr j) and 1) != 0) 1f else 0f
                    i[p] = if (((vi shr j) and 1) != 0) 1f else 0f
                }
            }
            out.add(Inst(KEYS[idx], w, r, i))
        }
        out
    }
}
`;

const outPath = path.join(__dirname, '..', 'engine', 'src', 'main', 'kotlin', 'xq', 'vision', 'jj', 'JjTemplates.kt');
fs.mkdirSync(path.dirname(outPath), { recursive: true });
fs.writeFileSync(outPath, kt);
console.log('written', outPath, kt.length, 'chars, items', items.length, 'b64', b64.length);
