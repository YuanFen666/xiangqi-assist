package com.xq.assist

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 应用内更新：查 GitHub Releases 最新版 → 下载 APK → 校验 SHA-256 → 交给系统安装器。
 * 同包名同签名的 APK 覆盖安装，SharedPreferences / filesDir 都保留。
 */
object UpdateChecker {

    /** 仓库全名，形如 "YourName/xiangqi-assist" */
    const val REPO = "YuanFen666/xiangqi-assist"

    private const val API = "https://api.github.com/repos/$REPO/releases/latest"

    data class Info(
        val version: String,      // 例如 "v0.3"
        val notes: String,        // release 正文
        val apkUrl: String,       // 下载地址
        val shaUrl: String?,      // .sha256 地址（可空）
        val size: Long            // 字节
    )

    fun currentVersion(ctx: Context): String =
        runCatching {
            @Suppress("DEPRECATION")
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        }.getOrNull() ?: "0"

    /** 语义化比较：latest 比 current 新返回 true */
    fun isNewer(latest: String, current: String): Boolean {
        fun parts(s: String) = s.trim().removePrefix("v").removePrefix("V")
            .split('.', '-', '+').mapNotNull { it.toIntOrNull() }
        val a = parts(latest)
        val b = parts(current)
        if (a.isEmpty()) return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** 查最新版；返回 null 表示已是最新 */
    suspend fun check(ctx: Context): Result<Info?> = withContext(Dispatchers.IO) {
        runCatching {
            val cur = currentVersion(ctx)
            val conn = open(API)
            try {
                if (conn.responseCode != 200) error("GitHub 返回 HTTP ${conn.responseCode}")
                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val tag = json.optString("tag_name").ifBlank { json.optString("name") }
                if (tag.isBlank()) error("release 没有 tag_name")
                if (!isNewer(tag, cur)) return@runCatching null

                val body = json.optString("body")
                val assets = json.optJSONArray("assets")
                var apkUrl = ""
                var shaUrl: String? = null
                var size = 0L
                for (i in 0 until (assets?.length() ?: 0)) {
                    val a = assets!!.getJSONObject(i)
                    val name = a.optString("name").lowercase()
                    when {
                        name.endsWith(".apk") -> {
                            apkUrl = a.optString("browser_download_url")
                            size = a.optLong("size")
                        }
                        name.endsWith(".sha256") -> shaUrl = a.optString("browser_download_url")
                    }
                }
                if (apkUrl.isBlank()) error("这个 release 里没有 .apk")
                Info(tag, body, apkUrl, shaUrl, size)
            } finally {
                conn.disconnect()
            }
        }
    }

    /** 下载到 cacheDir/updates/，返回文件；校验不通过抛异常 */
    suspend fun download(ctx: Context, info: Info, onProgress: (Int) -> Unit = {}): File =
        withContext(Dispatchers.IO) {
            val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
            val out = File(dir, "update-${info.version}.apk")
            if (out.exists() && info.size > 0 && out.length() == info.size && info.shaUrl == null) return@withContext out

            val conn = open(info.apkUrl)
            try {
                if (conn.responseCode != 200) error("下载失败 HTTP ${conn.responseCode}")
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.size
                var done = 0L
                val tmp = File(dir, "update.apk.part")
                conn.inputStream.use { input ->
                    tmp.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            done += n
                            if (total > 0) onProgress(((done * 100) / total).toInt())
                        }
                    }
                }
                info.shaUrl?.let { url ->
                    val want = fetchText(url).trim().substringBefore(' ').lowercase()
                    val got = sha256(tmp)
                    if (want.isNotBlank() && want != got) {
                        tmp.delete()
                        error("校验失败：期望 $want 实际 $got")
                    }
                }
                if (out.exists()) out.delete()
                if (!tmp.renameTo(out)) error("重命名失败")
                out
            } finally {
                conn.disconnect()
            }
        }

    /** 拉起系统安装器（需要 REQUEST_INSTALL_PACKAGES 权限） */
    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.updates", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
    }

    // ---------- 内部工具 ----------

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "xiangqi-assist")
        }

    private fun fetchText(url: String): String {
        val c = open(url)
        return try {
            c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
