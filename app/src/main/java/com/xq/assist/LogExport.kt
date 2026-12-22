package com.xq.assist

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 日志导出：把落盘的 xq.log（以及轮转出来的 xq.log.1）加上设备/版本/标定状态，
 * 复制到 cacheDir/updates/（FileProvider 已暴露该目录），然后拉起系统分享面板，
 * 可以直接发微信/QQ/邮件，或存到文件管理器。
 */
object LogExport {

    private const val TAG = "LogExport"
    private const val MAX_BODY = 1_200_000   // 正文最多带 1.2MB，避免分享出去太大

    /** 生成导出文件；失败返回 null */
    fun build(ctx: Context): File? {
        return try {
            val c = ctx.applicationContext
            val dir = File(c.cacheDir, "updates").apply { mkdirs() }
            // 只保留本次导出，旧的删掉
            dir.listFiles { f -> f.name.startsWith("xq-log-") && f.name.endsWith(".txt") }
                ?.forEach { it.delete() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val out = File(dir, "xq-log-$stamp.txt")
            val base = c.getExternalFilesDir(null)
            val cur = File(base, "xq.log")
            val old = File(base, "xq.log.1")

            val sb = StringBuilder()
            sb.append("=== 象棋助手日志导出 ===\n")
            sb.append("导出时间: ").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())).append('\n')
            sb.append("版本: ").append(UpdateChecker.currentVersion(c)).append(" (code ").append(versionCode(c)).append(")\n")
            sb.append("机型: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(", Android ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n")
            val dm = c.resources.displayMetrics
            sb.append("屏幕: ").append(dm.widthPixels).append('x').append(dm.heightPixels).append(" density=").append(dm.density).append('\n')
            try {
                sb.append("标定: hasCorners=").append(JjVision.hasCorners())
                    .append(" flipped=").append(JjVision.flipped())
                    .append(" ").append(Calib.status(c)).append('\n')
            } catch (t: Throwable) {
                sb.append("标定: 读取失败 ").append(t).append('\n')
            }
            sb.append("日志文件: ").append(cur.absolutePath)
                .append(" 当前=").append(if (cur.exists()) cur.length() else -1)
                .append(" 上一份=").append(if (old.exists()) old.length() else -1).append('\n')
            sb.append("=== 日志正文 ===\n")

            val body = StringBuilder()
            if (old.exists()) body.append(tailOf(old, MAX_BODY / 2))
            if (cur.exists()) body.append(tailOf(cur, MAX_BODY - body.length.coerceAtMost(MAX_BODY)))
            if (body.isEmpty()) body.append("(日志文件不存在)\n")
            sb.append(body)

            out.writeText(sb.toString(), Charsets.UTF_8)
            out
        } catch (t: Throwable) {
            LogFile.w(TAG, "build 失败：$t")
            null
        }
    }

    /**
     * 每局诊断包：报告文本 + 最近 8 张失败帧 + 最近 4 张原始抓屏诊断帧，压成一个 zip。
     * 报告本身只带日志尾部 1.2MB，避免整包过大；原始帧按修改时间取最新。
     */
    fun buildBundle(ctx: Context): File? {
        return try {
            val c = ctx.applicationContext
            val report = build(c) ?: return null
            val dir = File(c.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles { f -> f.name.startsWith("xq-diag-") && f.name.endsWith(".zip") }?.forEach { it.delete() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val out = File(dir, "xq-diag-$stamp.zip")
            // 注意：AutoReader 把失败帧/原始诊断帧写在 filesDir（内部私有目录）下，
            // 不是 getExternalFilesDir。之前这里用外部目录，真机点导出只打进 report.txt，
            // 一张帧都没有；2026-12-22 真机实测抓包后改为 filesDir。
            val base = c.filesDir
            java.util.zip.ZipOutputStream(out.outputStream().buffered()).use { z ->
                fun add(name: String, f: File) {
                    if (!f.isFile) return
                    z.putNextEntry(java.util.zip.ZipEntry(name))
                    f.inputStream().use { it.copyTo(z) }
                    z.closeEntry()
                }
                add("report.txt", report)
                val groups = listOf("jj_fail_frames" to 8, "jj_raw_diag" to 4)
                for ((dn, keep) in groups) {
                    val d = File(base, dn)
                    d.listFiles()?.sortedByDescending { it.lastModified() }?.take(keep)?.forEach { add("$dn/${it.name}", it) }
                }
            }
            out
        } catch (t: Throwable) {
            LogFile.w(TAG, "buildBundle 失败：$t")
            null
        }
    }

    /** 拉起系统分享面板。正文同时塞进 EXTRA_TEXT（有的接收方只读文本，拿不到文件附件），并另存一份到「下载」目录。 */
    fun share(ctx: Context) {
        val c = ctx.applicationContext
        val f = buildBundle(c)
        if (f == null) {
            Toast.makeText(c, "导出失败：读不到日志", Toast.LENGTH_LONG).show()
            return
        }
        val saved = saveToDownloads(c, f, "application/zip")
        try {
            val uri = FileProvider.getUriForFile(c, "${c.packageName}.updates", f)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "象棋助手诊断包 " + UpdateChecker.currentVersion(c))
                putExtra(Intent.EXTRA_TEXT, "象棋助手诊断包 ${f.name}（${f.length()} 字节）：含日志报告、最近失败帧与原始抓屏诊断帧，请用文件方式保存/发送。")
                clipData = ClipData.newUri(c.contentResolver, "xq-log", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(send, "导出诊断包").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            c.startActivity(chooser)
            LogFile.w(TAG, "导出诊断包：${f.name} ${f.length()} 字节" + (if (saved != null) "，已存 $saved" else ""))
            if (saved != null) Toast.makeText(c, "诊断包已存到 $saved", Toast.LENGTH_LONG).show()
        } catch (t: Throwable) {
            LogFile.w(TAG, "分享失败：$t")
            Toast.makeText(c, "导出失败：" + t.message, Toast.LENGTH_LONG).show()
        }
    }

    /** 分享文本：文件头信息 + 日志尾部约 12k 字符，纯文本渠道也能直接看到内容。 */
    private fun shareText(f: File): String {
        return try {
            val all = f.readText(Charsets.UTF_8)
            val tail = if (all.length <= 12000) all else all.substring(all.length - 12000)
            "象棋助手日志（${f.name}）\n" + tail
        } catch (t: Throwable) {
            "象棋助手日志（${f.name}）"
        }
    }

    /** 另存一份到公共「下载」目录（Android 10+ 走 MediaStore，不需要存储权限）；失败返回 null。 */
    private fun saveToDownloads(ctx: Context, f: File, mime: String): String? {
        if (Build.VERSION.SDK_INT < 29) return null
        return try {
            val cv = android.content.ContentValues().apply {
                put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime)
                put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val cr = ctx.contentResolver
            val uri = cr.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return null
            cr.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } }
            cv.clear()
            cv.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0)
            cr.update(uri, cv, null, null)
            "下载/${f.name}"
        } catch (t: Throwable) {
            LogFile.w(TAG, "存下载目录失败：$t")
            null
        }
    }

    /** 只取文件尾部 maxBytes 字节，按行对齐 */
    private fun tailOf(f: File, maxBytes: Int): String {
        return try {
            val len = f.length()
            val skip = (len - maxBytes).coerceAtLeast(0L)
            val bytes = java.io.ByteArrayOutputStream()
            f.inputStream().use { input ->
                var toSkip = skip
                while (toSkip > 0) {
                    val n = input.skip(toSkip)
                    if (n <= 0) break
                    toSkip -= n
                }
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    bytes.write(buf, 0, n)
                }
            }
            val text = String(bytes.toByteArray(), Charsets.UTF_8)
            if (skip > 0) text.substringAfter('\n', text) else text
        } catch (t: Throwable) {
            "(读取 ${f.name} 失败：$t)\n"
        }
    }

    @Suppress("DEPRECATION")
    private fun versionCode(ctx: Context): Long {
        return try {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
        } catch (t: Throwable) {
            0L
        }
    }
}
