package xq.vision.jj

/**
 * 识别器公共数据类（契约 §3，B/C/D 依赖，字段名不可改）。
 * 每个 Float 统计字段旁保留一份 internal 的 Double 影子值（和 JS 的 double 完全一致），
 * 识别内部计算一律用影子值，对外照旧读 Float 字段。
 */
class JjSample {
    var meanL = 0f; var redR = 0f; var darkR = 0f; var brightR = 0f
    var warmR = 0f; var inkR = 0f; var redInkR = 0f; var darkInkR = 0f
    var inkCoreR = 0f; var redInkCoreR = 0f; var darkInkCoreR = 0f
    var coreN = 0; var n = 0; var skipped = 0
    var patchW: FloatArray? = null    // 576 个 0/255（24×24，与 JS Uint8Array 同值）
    var patchR: FloatArray? = null
    var patchI: FloatArray? = null
    var patchValid: ByteArray? = null  // 576，1=有效

    internal var hasD = false
    internal var dMeanL = 0.0; internal var dRedR = 0.0; internal var dDarkR = 0.0
    internal var dBrightR = 0.0; internal var dWarmR = 0.0; internal var dInkR = 0.0
    internal var dRedInkR = 0.0; internal var dDarkInkR = 0.0
    internal var dInkCoreR = 0.0; internal var dRedInkCoreR = 0.0; internal var dDarkInkCoreR = 0.0

    internal fun meanLD(): Double = if (hasD) dMeanL else meanL.toDouble()
    internal fun redRD(): Double = if (hasD) dRedR else redR.toDouble()
    internal fun darkRD(): Double = if (hasD) dDarkR else darkR.toDouble()
    internal fun brightRD(): Double = if (hasD) dBrightR else brightR.toDouble()
    internal fun warmRD(): Double = if (hasD) dWarmR else warmR.toDouble()
    internal fun inkRD(): Double = if (hasD) dInkR else inkR.toDouble()
    internal fun redInkRD(): Double = if (hasD) dRedInkR else redInkR.toDouble()
    internal fun darkInkRD(): Double = if (hasD) dDarkInkR else darkInkR.toDouble()
    internal fun inkCoreRD(): Double = if (hasD) dInkCoreR else inkCoreR.toDouble()
    internal fun redInkCoreRD(): Double = if (hasD) dRedInkCoreR else redInkCoreR.toDouble()
    internal fun darkInkCoreRD(): Double = if (hasD) dDarkInkCoreR else darkInkCoreR.toDouble()
}

class JjBgModel {
    var warmThreshold = 0.25f
    var hiTh = 0f; var loTh = 0f; var inkTh = 0.30f
    // learnBackground 写出的统计量
    var meanWarm = 0f; var meanRed = 0f; var meanDark = 0f
    var meanL = 0f; var stdL = 1f; var meanBright = 0f; var stdBright = 1f
    var meanRedRaw = 0f; var stdRed = 0.01f; var meanDarkRaw = 0f; var stdDark = 0.01f
    // calibrateBoardLevel 写出的量
    var boardL = 0f; var mad = 0f; var levelN = 0
    var inkThOcc = 0f; var boardInkMed = -1f; var inkGap = 0f; var inkOk = 0

    internal var warmThresholdSet = false
    internal var levelSet = false
    internal var inkThOccSet = false
    internal var warmThresholdD = 0.25
    internal var hiThD = 0.0; internal var loThD = 0.0; internal var inkThD = 0.30
    internal var boardLD = 0.0; internal var inkThOccD = 0.0; internal var inkGapD = 0.0
    internal var boardInkMedD = -1.0
}

class JjClassifyResult {
    var grid: IntArray = IntArray(90)
    var conf: FloatArray = FloatArray(90)
    var codes: IntArray = IntArray(90)     // JS 编码（红 1..7 黑 8..14），空 0
    var tplFail = 0; var repaired = 0
    var repairedSquares: IntArray = IntArray(0)   // 被数量/将帅修复改过编码的格子（合法兜底重采样用）
    var hidden: IntArray = IntArray(90); var hiddenCount = 0
}

class JjColorOpts(
    var warmTh: Float = 0.20f, var redTh: Float = 0.20f, var inkMin: Float = 0.05f,
    var darkMin: Float = 0.20f, var darkFace: Float = 0.45f,
    var redInkMin: Float = 0.01f, var redInkRatio: Float = 0.30f
)

class JjColorResult {
    var grid: IntArray = IntArray(90); var conf: FloatArray = FloatArray(90)
    var codes: IntArray = IntArray(90)
}
