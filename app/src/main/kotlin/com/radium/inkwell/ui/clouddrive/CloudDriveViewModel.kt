package com.radium.inkwell.ui.clouddrive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.radium.inkwell.core.webdav.WebDavCertificatePin
import com.radium.inkwell.data.prefs.CloudDriveConfig
import com.radium.inkwell.data.prefs.CloudDrivePrefs
import com.radium.inkwell.data.repo.CloudDriveRepository
import com.radium.inkwell.data.repo.CloudEntry
import com.radium.inkwell.data.repo.LocalImportResult
import com.radium.inkwell.data.repo.describeSyncError
import com.radium.inkwell.ui.components.MessageBus
import com.radium.inkwell.util.LocalNetworkAccess
import com.radium.inkwell.util.LocalNetworkPermissionMissing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CloudDriveUiState(
    val loaded: Boolean = false,
    /** 0=连接配置 1=浏览 */
    val tab: Int = 1,
    val configured: Boolean = false,
    // 连接配置草稿
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val directory: String = CloudDriveConfig.DEFAULT_DIRECTORY,
    val allowSelfSignedCertificate: Boolean = false,
    val trustedCertificate: WebDavCertificatePin? = null,
    val certificateCandidate: WebDavCertificatePin? = null,
    val testing: Boolean = false,
    // 浏览
    /** 目录栈：每个元素是一级文件夹名，空=根目录。面包屑由它生成。 */
    val pathStack: List<String> = emptyList(),
    val entries: List<CloudEntry> = emptyList(),
    val query: String = "",
    val selected: Set<String> = emptySet(),
    val loading: Boolean = false,
    val transferring: Boolean = false,
    val error: String? = null,
    val results: Map<String, String?> = emptyMap(),
    val askLocalNetwork: Boolean = false,
) {
    val busy: Boolean get() = testing || transferring
}

class CloudDriveViewModel(
    private val prefs: CloudDrivePrefs,
    private val repo: CloudDriveRepository,
    private val localNetwork: LocalNetworkAccess,
) : ViewModel() {

    private val _state = MutableStateFlow(CloudDriveUiState())
    val state: StateFlow<CloudDriveUiState> = _state.asStateFlow()

    val messages = MessageBus()

    /** 试读下载成功后，把书 id 交给导航层直接打开阅读器。 */
    private val _openReader = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val openReader: SharedFlow<String> = _openReader

    private var loadJob: Job? = null
    private var transferJob: Job? = null
    private var afterLocalNetworkGrant: (() -> Unit)? = null

    init {
        viewModelScope.launch {
            val c = prefs.config.first()
            _state.update {
                it.copy(
                    loaded = true,
                    configured = c.isConfigured,
                    url = c.url,
                    username = c.username,
                    password = c.password,
                    directory = c.directory,
                    trustedCertificate = c.trustedCertificate,
                    allowSelfSignedCertificate = c.trustedCertificate != null,
                    tab = if (c.isConfigured) 1 else 0,
                )
            }
            if (c.isConfigured) load()
        }
    }

    fun setTab(tab: Int) {
        if (_state.value.busy) return
        _state.update { it.copy(tab = tab) }
    }

    // ---- 连接配置 ----

    fun setUrl(v: String) = _state.update { if (it.testing) it else it.copy(url = v, certificateCandidate = null) }
    fun setUsername(v: String) = _state.update { if (it.testing) it else it.copy(username = v) }
    fun setPassword(v: String) = _state.update { if (it.testing) it else it.copy(password = v) }
    fun setDirectory(v: String) = _state.update { if (it.testing) it else it.copy(directory = v) }
    fun setAllowSelfSigned(v: Boolean) = _state.update {
        if (it.testing) it else it.copy(allowSelfSignedCertificate = v, certificateCandidate = null)
    }

    fun dismissCertificate() = _state.update { it.copy(certificateCandidate = null) }

    fun confirmCertificate() {
        val candidate = _state.value.certificateCandidate ?: return
        viewModelScope.launch { doTestAndSave(candidate) }
    }

    fun testAndSave() {
        if (_state.value.testing) return
        viewModelScope.launch { doTestAndSave(null) }
    }

    private suspend fun doTestAndSave(confirmed: WebDavCertificatePin?) {
        val s = _state.value
        _state.update { it.copy(testing = true, certificateCandidate = null, error = null) }
        try {
            val url = s.url.trim()
            val certificate = if (s.allowSelfSignedCertificate && url.startsWith("https://", ignoreCase = true)) {
                confirmed ?: repo.inspectCertificate(url)
            } else {
                null
            }
            if (certificate != null && certificate != s.trustedCertificate && confirmed == null) {
                _state.update { it.copy(testing = false, certificateCandidate = certificate) }
                return
            }
            repo.testConnection(url, s.username.trim(), s.password, certificate).getOrThrow()
            prefs.save(url, s.username.trim(), s.password, s.directory, certificate)
            _state.update {
                it.copy(
                    testing = false,
                    configured = true,
                    trustedCertificate = certificate,
                    tab = 1,
                    error = null,
                )
            }
            messages.emit("云盘连接已保存")
            load()
        } catch (e: CancellationException) {
            _state.update { it.copy(testing = false) }
            throw e
        } catch (e: LocalNetworkPermissionMissing) {
            _state.update { it.copy(testing = false) }
            askLocalNetwork { viewModelScope.launch { doTestAndSave(confirmed) } }
        } catch (e: Exception) {
            _state.update { it.copy(testing = false, error = describeSyncError(e)) }
        }
    }

    fun disconnect() {
        if (_state.value.busy) return
        viewModelScope.launch {
            prefs.disconnect()
            loadJob?.cancel()
            _state.update {
                it.copy(
                    configured = false,
                    url = "", username = "", password = "",
                    directory = CloudDriveConfig.DEFAULT_DIRECTORY,
                    trustedCertificate = null, allowSelfSignedCertificate = false,
                    pathStack = emptyList(), entries = emptyList(), selected = emptySet(),
                    results = emptyMap(), error = null, tab = 0,
                )
            }
            messages.emit("已断开云盘连接")
        }
    }

    // ---- 浏览 ----

    fun load() {
        if (_state.value.transferring) return
        loadJob?.cancel()
        _state.update { it.copy(loading = true, error = null, selected = emptySet(), results = emptyMap()) }
        loadJob = viewModelScope.launch {
            try {
                val path = _state.value.pathStack.joinToString("/")
                val entries = repo.list(path)
                _state.update { it.copy(entries = entries, loading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: LocalNetworkPermissionMissing) {
                _state.update { it.copy(loading = false, error = describeSyncError(e)) }
                askLocalNetwork { load() }
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = describeSyncError(e)) }
            }
        }
    }

    /** 进入子文件夹：把名字压入目录栈并重新加载。 */
    fun enter(entry: CloudEntry) {
        if (!entry.isDirectory || _state.value.busy) return
        _state.update { it.copy(pathStack = it.pathStack + entry.name, query = "") }
        load()
    }

    /** 面包屑回退到某一层。index = 回退后保留的层级数，0=根目录。 */
    fun navigateTo(index: Int) {
        if (_state.value.busy) return
        val kept = _state.value.pathStack.take(index.coerceIn(0, _state.value.pathStack.size))
        if (kept == _state.value.pathStack) return
        _state.update { it.copy(pathStack = kept, query = "") }
        load()
    }

    fun setQuery(v: String) = _state.update { it.copy(query = v) }

    /** 当前目录下、按搜索过滤后的可见条目。 */
    fun visibleEntries(state: CloudDriveUiState): List<CloudEntry> {
        val q = state.query.trim()
        if (q.isEmpty()) return state.entries
        return state.entries.filter { it.name.contains(q, ignoreCase = true) }
    }

    fun select(entry: CloudEntry) = _state.update { s ->
        if (s.transferring || entry.key in s.results && s.results[entry.key] == null) s else {
            val selected = if (entry.key in s.selected) s.selected - entry.key else s.selected + entry.key
            s.copy(selected = selected)
        }
    }

    fun selectAll() = _state.update { s ->
        if (s.transferring) s else {
            val visible = visibleEntries(s).filter { !it.isDirectory && (it.key !in s.results || s.results[it.key] != null) }
            val keys = visible.map { it.key }.toSet()
            s.copy(selected = if (keys.isNotEmpty() && keys == s.selected) emptySet() else keys)
        }
    }

    fun downloadSelected() {
        val s = _state.value
        val selection = s.entries.filter { !it.isDirectory && it.key in s.selected }
        if (s.loading || s.transferring || selection.isEmpty()) return
        transferJob?.cancel()
        _state.update { it.copy(transferring = true, results = emptyMap()) }
        transferJob = viewModelScope.launch {
            var added = 0
            var existing = 0
            var failed = 0
            // 试读直开：下载完成后打开第一本成功导入的书（默认不入书架）。
            var firstBookId: String? = null
            try {
                for (entry in selection) {
                    val error = try {
                        val result = repo.download(entry)
                        when (result) {
                            is LocalImportResult.Added -> added++
                            is LocalImportResult.AlreadyOnShelf -> existing++
                        }
                        if (firstBookId == null) firstBookId = result.bookId
                        null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failed++
                        describeSyncError(e)
                    }
                    _state.update { it.copy(results = it.results + (entry.key to error)) }
                }
                val msg = buildString {
                    if (added > 0) append("已下载 $added 本，可继续阅读（未加入书架）")
                    if (existing > 0) append(if (isEmpty()) "书架已有 $existing 本" else " · 书架已有 $existing 本")
                    if (failed > 0) append(if (isEmpty()) "失败 $failed 本" else " · 失败 $failed 本")
                }
                messages.emit(msg.ifEmpty { "没有可下载的文件" })
                _state.update { it.copy(transferring = false, selected = emptySet()) }
                firstBookId?.let { _openReader.tryEmit(it) }
            } catch (e: CancellationException) {
                _state.update { it.copy(transferring = false) }
                throw e
            }
        }
    }

    /** 双击文件：下载单个文件并直接打开阅读器（试读，不入书架），无确认弹窗。 */
    fun downloadOne(entry: CloudEntry) {
        val s = _state.value
        if (s.loading || s.transferring || entry.isDirectory) return
        if (entry.key in s.results && s.results[entry.key] == null) return
        transferJob?.cancel()
        _state.update { it.copy(transferring = true, results = emptyMap(), selected = emptySet()) }
        transferJob = viewModelScope.launch {
            try {
                val result = repo.download(entry)
                _state.update { it.copy(results = mapOf(entry.key to null), transferring = false) }
                messages.emit(
                    when (result) {
                        is LocalImportResult.Added -> "已下载，可继续阅读（未加入书架）"
                        is LocalImportResult.AlreadyOnShelf -> "书架已有这本书"
                    }
                )
                _openReader.tryEmit(result.bookId)
            } catch (e: CancellationException) {
                _state.update { it.copy(transferring = false) }
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(results = mapOf(entry.key to describeSyncError(e)), transferring = false) }
            }
        }
    }

    fun cancelTransfer() {
        transferJob?.cancel()
        _state.update { it.copy(transferring = false) }
    }

    // ---- 局域网权限 ----

    fun onLocalNetworkPermissionResult(granted: Boolean) {
        _state.update { it.copy(askLocalNetwork = false) }
        if (granted) afterLocalNetworkGrant?.invoke()
        afterLocalNetworkGrant = null
    }

    fun dismissLocalNetwork() {
        _state.update { it.copy(askLocalNetwork = false) }
        afterLocalNetworkGrant = null
    }

    private fun askLocalNetwork(then: () -> Unit) {
        afterLocalNetworkGrant = then
        _state.update { it.copy(askLocalNetwork = true) }
    }
}
