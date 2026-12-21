package com.radium.inkwell.data.prefs

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.radium.inkwell.core.webdav.WebDavCertificatePin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

private val Context.cloudDriveDataStore by preferencesDataStore(
    name = "clouddrive",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** 网络云盘连接配置。与官方同步的 [WebDavPrefs] 完全隔离，只用于浏览/下载小说文件。 */
data class CloudDriveConfig(
    val url: String = "",
    val username: String = "",
    val password: String = "",
    /** 起始目录，空串表示 WebDAV 根目录。 */
    val directory: String = "",
    val trustedCertificate: WebDavCertificatePin? = null,
) {
    val isConfigured: Boolean get() = url.isNotBlank() && username.isNotBlank()

    companion object {
        const val DEFAULT_DIRECTORY = ""
    }
}

class CloudDrivePrefs(
    private val context: Context,
    private val cipher: SecretCipher = KeystoreSecretCipher(),
) {
    private object Keys {
        val URL = stringPreferencesKey("url")
        val USERNAME = stringPreferencesKey("username")
        val PASSWORD = stringPreferencesKey("password")
        val DIRECTORY = stringPreferencesKey("directory")
        val CERTIFICATE_ORIGIN = stringPreferencesKey("certificate_origin")
        val CERTIFICATE_SHA256 = stringPreferencesKey("certificate_sha256")
    }

    val config: Flow<CloudDriveConfig> = context.cloudDriveDataStore.data.map { p ->
        val url = p[Keys.URL] ?: ""
        val origin = p[Keys.CERTIFICATE_ORIGIN]
        val sha256 = p[Keys.CERTIFICATE_SHA256]
        CloudDriveConfig(
            url = url,
            username = p[Keys.USERNAME] ?: "",
            password = cipher.read(p[Keys.PASSWORD] ?: "").value,
            directory = p[Keys.DIRECTORY] ?: CloudDriveConfig.DEFAULT_DIRECTORY,
            trustedCertificate = if (origin != null && sha256 != null) {
                WebDavCertificatePin(origin, sha256).takeIf { it.matches(url) }
            } else {
                null
            },
        )
    }.flowOn(Dispatchers.IO)

    suspend fun save(
        url: String,
        username: String,
        password: String,
        directory: String,
        certificate: WebDavCertificatePin? = null,
    ) {
        require(certificate == null || certificate.matches(url)) { "证书与云盘地址不匹配" }
        val stored = if (password.isEmpty()) "" else cipher.encrypt(password)
        context.cloudDriveDataStore.edit { p ->
            p[Keys.URL] = url.trim()
            p[Keys.USERNAME] = username.trim()
            p[Keys.PASSWORD] = stored
            p[Keys.DIRECTORY] = directory.trim()
            if (certificate == null) {
                p.remove(Keys.CERTIFICATE_ORIGIN)
                p.remove(Keys.CERTIFICATE_SHA256)
            } else {
                p[Keys.CERTIFICATE_ORIGIN] = certificate.origin
                p[Keys.CERTIFICATE_SHA256] = certificate.sha256
            }
        }
    }

    suspend fun saveDirectoryOnly(directory: String) {
        context.cloudDriveDataStore.edit { it[Keys.DIRECTORY] = directory.trim() }
    }

    suspend fun disconnect() {
        context.cloudDriveDataStore.edit { p ->
            p[Keys.URL] = ""
            p[Keys.USERNAME] = ""
            p[Keys.PASSWORD] = ""
            p[Keys.DIRECTORY] = CloudDriveConfig.DEFAULT_DIRECTORY
            p.remove(Keys.CERTIFICATE_ORIGIN)
            p.remove(Keys.CERTIFICATE_SHA256)
        }
    }

    suspend fun current(): CloudDriveConfig = config.first()
}
