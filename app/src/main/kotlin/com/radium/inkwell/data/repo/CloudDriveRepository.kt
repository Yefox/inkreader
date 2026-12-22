package com.radium.inkwell.data.repo

import android.content.Context
import com.radium.inkwell.core.webdav.WebDavCertificatePin
import com.radium.inkwell.core.webdav.WebDavClient
import com.radium.inkwell.core.webdav.inspectWebDavCertificate
import com.radium.inkwell.data.prefs.CloudDriveConfig
import com.radium.inkwell.data.prefs.CloudDrivePrefs
import com.radium.inkwell.util.LocalNetworkAccess
import com.radium.inkwell.util.LocalNetworkPermissionMissing
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.Locale

/**
 * 网络云盘：独立自备 WebDAV 连接，只做浏览目录 + 下载小说文件试读直开（不进书架），不参与官方同步。
 * 连接配置只从 [CloudDrivePrefs] 读，与 [WebDavRepository] 那套完全隔离。
 */
class CloudDriveRepository(
    private val context: Context,
    private val prefs: CloudDrivePrefs,
    private val books: BookRepository,
    private val localNetwork: LocalNetworkAccess,
    private val http: OkHttpClient,
) {
    private suspend fun clientFor(config: CloudDriveConfig): WebDavClient {
        check(config.isConfigured) { "尚未配置网络云盘" }
        if (localNetwork.isBlocked(config.url)) throw LocalNetworkPermissionMissing()
        return WebDavClient(config.url, config.username, config.password, http, config.trustedCertificate)
    }

    /** 测连接（用传入的草稿配置，不落盘）。 */
    suspend fun testConnection(
        url: String,
        username: String,
        password: String,
        certificate: WebDavCertificatePin? = null,
    ): Result<Unit> = WebDavClient(url, username, password, http, certificate).check()

    /** 探测 HTTPS 证书指纹（自签名场景）。 */
    suspend fun inspectCertificate(url: String): WebDavCertificatePin = inspectWebDavCertificate(url, http)

    /** 列出目录下可直接进入的文件夹与可下载的书文件（txt/epub），按文件夹在前、名称排序。 */
    suspend fun list(path: String): List<CloudEntry> = withContext(Dispatchers.IO) {
        val config = prefs.config.first()
        val client = clientFor(config)
        val base = joinRemote(config.directory.trim('/'), path)
        val entries = client.listEntries(base)
        entries.mapNotNull { entry ->
            if (entry.isDirectory) {
                CloudEntry(
                    name = entry.name, path = joinRemote(base, entry.name),
                    isDirectory = true, size = 0, lastModified = entry.lastModified,
                )
            } else {
                val ext = entry.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                if (ext !in BOOK_EXTENSIONS) return@mapNotNull null
                CloudEntry(
                    name = entry.name, path = joinRemote(base, entry.name),
                    isDirectory = false, size = entry.size, lastModified = entry.lastModified,
                )
            }
        }
    }

    /**
     * 下载一本书并以「试读」方式打开：文件照常解析、建目录，但书行不进书架（inShelf=false），
     * 供 UI 下载完直接打开阅读器。用 [WebDavClient.get] 取字节写进缓存临时文件，
     * 再走 [BookRepository.importLocalFile] 的解析/去重。文件名里的 hash 后缀在导入前清掉。
     */
    suspend fun download(
        entry: CloudEntry,
        onProgress: (Float) -> Unit = {},
    ): LocalImportResult = withContext(Dispatchers.IO) {
        check(!entry.isDirectory) { "不能下载文件夹" }
        val config = prefs.config.first()
        val client = clientFor(config)
        val bytes = client.getWithProgress(entry.path, onProgress) ?: error("云端文件不存在或已被移除")
        val ext = entry.name.substringAfterLast('.', "txt").lowercase(Locale.ROOT)
        val displayName = cleanBookName(entry.name)
        val temp = File.createTempFile("clouddrive-", ".$ext", context.cacheDir)
        try {
            temp.writeBytes(bytes)
            val result = books.importLocalFile(temp, displayName, inShelf = false)
            UsageLog.event("clouddrive.download", "ext" to ext)
            result.getOrThrow()
        } finally {
            temp.delete()
        }
    }

    /** 拼接 WebDAV 远程路径，去掉多余斜杠。 */
    private fun joinRemote(base: String, child: String): String {
        val b = base.trim('/')
        val c = child.trim('/')
        return when {
            b.isEmpty() -> c
            c.isEmpty() -> b
            else -> "$b/$c"
        }
    }

    companion object {
        private val BOOK_EXTENSIONS = setOf("txt", "epub")

        /** 书名末尾的 hash 后缀：`-` + 6~8 位十六进制，如 `警案陆令-c742428.txt`。 */
        private val HASH_SUFFIX = Regex("-[0-9a-fA-F]{6,8}$")

        /** 去掉扩展名前的 hash 后缀，让书架显示干净书名。 */
        internal fun cleanBookName(fileName: String): String {
            val dot = fileName.lastIndexOf('.')
            val (base, ext) = if (dot > 0) {
                fileName.substring(0, dot) to fileName.substring(dot)
            } else {
                fileName to ""
            }
            return HASH_SUFFIX.replace(base, "").trim() + ext
        }
    }
}

/** 云盘目录项：文件夹可进入，书文件可下载。 */
data class CloudEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: String = "",
) {
    val key: String get() = path
    val extension: String get() = name.substringAfterLast('.', "").uppercase(Locale.ROOT)
}
