package com.radium.inkwell.ui.clouddrive

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppFormField
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppLoadingIndicator
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.AppToolbar
import com.radium.inkwell.ui.components.BackButton
import com.radium.inkwell.ui.components.CollectMessages
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.DeterminateProgressBar
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.FloatingGlassBar
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.SearchField
import com.radium.inkwell.ui.components.SecondaryButton
import com.radium.inkwell.ui.components.SettingBlock
import com.radium.inkwell.ui.components.SettingFootnote
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.SwitchRow
import com.radium.inkwell.ui.components.ToolbarTitle
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.settingsPageColor
import com.radium.inkwell.util.LocalNetworkAccess
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * 网络云盘（浏览页）：从书架旁「网盘」进入，直接就是文件列表/文件夹，逐层进入。
 * 连接配置独立在 [CloudDriveConfigScreen]（设置 → 同步与存储 → 网络云盘）。
 */
@Composable
fun CloudDriveScreen(
    onBack: () -> Unit,
    onOpenBook: (String) -> Unit,
    viewModel: CloudDriveViewModel,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    CollectMessages(viewModel.messages, snackbar)

    // 试读下载成功后直接打开阅读器（书未进书架）
    LaunchedEffect(Unit) {
        viewModel.openReader.collect { id -> onOpenBook(id) }
    }

    BackHandler(enabled = state.pathStack.isNotEmpty()) {
        viewModel.navigateTo(state.pathStack.size - 1)
    }

    val pageColor = settingsPageColor()
    val enabled = !state.loading && !state.transferring
    // 固定窄栏：标题「网络云盘」始终在左侧同一位置，不像大标题栏那样滚动时折叠成居中小标题；
    // 面包屑和搜索框放进 bottomContent，跟着顶栏固定、不随列表滚走（同书源管理/净化替换页）。
    val listHeader: @Composable () -> Unit = {
        if (state.configured) DriveListHeader(state, viewModel, enabled)
    }
    AppScaffold(
        avoidIme = true,
        containerColor = pageColor,
        topBar = {
            AppToolbar(
                navigationIcon = { BackButton(onClick = onBack) },
                containerColor = pageColor,
                actions = {
                    AppIconButton(onClick = viewModel::load, enabled = state.configured && !state.busy) {
                        Icon(AppIcons.Refresh, contentDescription = "刷新")
                    }
                },
                bottomContent = listHeader,
            ) {
                ToolbarTitle("网络云盘")
            }
        },
        floatingToolbar = { CloudDriveDownloadBar(state) },
        snackbarHost = { AppSnackbarHost(snackbar) },
    ) { padding ->
        if (!state.loaded) return@AppScaffold
        BrowsePanel(state, viewModel, padding)
    }
}

/** 顶栏下方的固定头：面包屑（逐级路径）+ 当前目录搜索框。 */
@Composable
private fun DriveListHeader(state: CloudDriveUiState, viewModel: CloudDriveViewModel, enabled: Boolean) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = cardMargin(), vertical = Dimens.gapXS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BreadcrumbCrumb(
                label = "根目录",
                current = state.pathStack.isEmpty(),
                enabled = enabled,
                onClick = { viewModel.navigateTo(0) },
            )
            state.pathStack.forEachIndexed { index, name ->
                Icon(
                    AppIcons.ArrowRight,
                    contentDescription = null,
                    modifier = Modifier.size(Dimens.iconSm).clearAndSetSemantics {},
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                BreadcrumbCrumb(
                    label = name,
                    current = index == state.pathStack.lastIndex,
                    enabled = enabled,
                    onClick = { viewModel.navigateTo(index + 1) },
                )
            }
        }
        SearchField(
            value = state.query,
            onValueChange = viewModel::setQuery,
            placeholder = "搜索当前目录…",
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = cardMargin(), vertical = Dimens.gapXS),
        )
    }
}

/** 下载进度工具栏：底部玻璃胶囊，一行依次是进度条 → 状态文字 → 文件名。 */
@Composable
private fun CloudDriveDownloadBar(state: CloudDriveUiState) {
    FloatingGlassBar(visible = state.transferring) { contrast ->
        Row(
            Modifier.padding(horizontal = Dimens.gapM, vertical = Dimens.gapXS),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
        ) {
            DeterminateProgressBar(
                progress = state.transferProgress,
                modifier = Modifier.weight(1f),
            )
            Text(
                if (state.transferProgress >= 1f) "正在解析…" else "下载中 ${(state.transferProgress * 100).toInt()}%",
                style = MiuixTheme.textStyles.body2,
                color = contrast.readable(MiuixTheme.colorScheme.onSurface),
                maxLines = 1,
            )
            Text(
                state.transferName,
                style = MiuixTheme.textStyles.body2,
                color = contrast.readable(MiuixTheme.colorScheme.onSurfaceVariantSummary),
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * 网络云盘连接配置页（设置 → 同步与存储 → 网络云盘）。
 * 只负责填自备 WebDAV 地址/账号/密码并测试保存，与浏览页彼此独立。
 */
@Composable
fun CloudDriveConfigScreen(
    onBack: () -> Unit,
    viewModel: CloudDriveViewModel,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    CollectMessages(viewModel.messages, snackbar)

    val localNetworkPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> viewModel.onLocalNetworkPermissionResult(granted) }

    val pageColor = settingsPageColor()
    AppScaffold(
        avoidIme = true,
        containerColor = pageColor,
        topBar = {
            AppToolbar(
                navigationIcon = { BackButton(onClick = onBack) },
                containerColor = pageColor,
            ) {
                ToolbarTitle("网络云盘配置")
            }
        },
        snackbarHost = { AppSnackbarHost(snackbar) },
    ) { padding ->
        if (!state.loaded) return@AppScaffold
        ConfigPanel(state, viewModel, padding)
    }

    // 证书确认
    state.certificateCandidate?.let { cert ->
        AppAlertDialog(
            onDismissRequest = viewModel::dismissCertificate,
            title = "信任此证书？",
            confirmText = "信任并保存",
            onConfirm = viewModel::confirmCertificate,
            text = "服务器提供了自签名证书，指纹：\n${cert.sha256}\n\n仅在确认是你自己的服务器时信任。",
        )
    }
    // 局域网权限
    if (state.askLocalNetwork) {
        AppAlertDialog(
            onDismissRequest = viewModel::dismissLocalNetwork,
            title = "需要「附近设备」权限",
            confirmText = "去授权",
            onConfirm = {
                viewModel.dismissLocalNetwork()
                localNetworkPermission.launch(LocalNetworkAccess.PERMISSION)
            },
            text = "云盘地址在局域网里，需要授予「附近设备」权限才能连接。",
        )
    }
}

@Composable
private fun ConfigPanel(
    state: CloudDriveUiState,
    viewModel: CloudDriveViewModel,
    padding: PaddingValues,
) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(padding.horizontalOnly())
            .pageScroll()
            .verticalScroll(rememberScrollState(), overscrollEffect = null)
            .padding(
                top = padding.calculateTopPadding() + Dimens.gapS,
                bottom = Dimens.gapXL + padding.calculateBottomPadding(),
            ),
    ) {
        SettingGroup {
            SettingBlock {
                AppFormField(
                    value = state.url,
                    onValueChange = viewModel::setUrl,
                    label = "WebDAV 地址",
                    placeholder = "https://dav.example.com",
                    enabled = !state.testing,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                AppFormField(
                    value = state.username,
                    onValueChange = viewModel::setUsername,
                    label = "账号",
                    enabled = !state.testing,
                )
                AppFormField(
                    value = state.password,
                    onValueChange = viewModel::setPassword,
                    label = "密码 / 应用码",
                    enabled = !state.testing,
                    visualTransformation = PasswordVisualTransformation(),
                )
                AppFormField(
                    value = state.directory,
                    onValueChange = viewModel::setDirectory,
                    label = "起始目录",
                    placeholder = "留空表示根目录",
                    enabled = !state.testing,
                    supportingText = "浏览从此目录开始，留空即 WebDAV 根目录",
                )
                SwitchRow(
                    title = "信任自签名证书",
                    checked = state.allowSelfSignedCertificate,
                    onCheckedChange = viewModel::setAllowSelfSigned,
                    enabled = !state.testing,
                )
            }
        }
        state.error?.let { SettingFootnote(it, color = MiuixTheme.colorScheme.error) }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = cardMargin(), vertical = Dimens.gapS),
            horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
        ) {
            PrimaryButton(
                text = if (state.testing) "正在连接…" else "测试并保存",
                onClick = { viewModel.testAndSave() },
                modifier = Modifier.weight(1f),
                enabled = !state.testing && state.url.isNotBlank() && state.username.isNotBlank(),
            )
            if (state.configured) {
                SecondaryButton(
                    text = "断开",
                    onClick = viewModel::disconnect,
                    enabled = !state.testing,
                )
            }
        }
        SettingFootnote(
            "云盘使用独立的自备 WebDAV 连接，与官方同步互不影响。保存后回书架点「网盘」即可浏览并双击下载阅读。",
            modifier = Modifier.padding(horizontal = cardMargin()),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BrowsePanel(
    state: CloudDriveUiState,
    viewModel: CloudDriveViewModel,
    padding: PaddingValues,
) {
    val enabled = !state.loading && !state.transferring
    val visible = viewModel.visibleEntries(state)
    // 云盘列表走紧凑行距：上下 8dp（默认 16dp 太松，一行看着像 80dp 的高块），仍守住 56dp 触控下限
    val rowPadding = PaddingValues(horizontal = Dimens.listHorizontal, vertical = Dimens.gapS)
    // 单个 LazyColumn 装文件列表：顶栏（含固定的面包屑/搜索）与导航栏高度垫在首尾。
    LazyColumn(
        Modifier
            .fillMaxSize()
            .padding(padding.horizontalOnly())
            .pageScroll(),
        contentPadding = PaddingValues(
            top = padding.calculateTopPadding() + Dimens.gapS,
            bottom = padding.calculateBottomPadding() + Dimens.gapS,
        ),
        overscrollEffect = null,
    ) {
        if (!state.configured) {
            item(key = "unconfigured") {
                SettingFootnote(
                    "尚未配置云盘，请先到 设置 → 同步与存储 → 网络云盘 填写地址并测试保存。",
                    color = MiuixTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = cardMargin()),
                )
            }
            return@LazyColumn
        }
        state.error?.let { error ->
            item(key = "error") {
                SettingFootnote(error, color = MiuixTheme.colorScheme.error)
                if (state.entries.isEmpty()) {
                    AppTextButton("重试", onClick = viewModel::load, modifier = Modifier.padding(horizontal = cardMargin()))
                }
            }
        }
        if (state.loading) {
            item(key = "loading") {
                Row(
                    Modifier.fillMaxWidth().padding(Dimens.gapXL),
                    horizontalArrangement = Arrangement.Center,
                ) { AppLoadingIndicator() }
            }
        } else if (visible.isEmpty() && state.error == null) {
            item(key = "empty") {
                SettingFootnote(
                    if (state.query.isNotBlank()) "没有符合条件的文件" else "这个目录里没有文件夹或 txt/epub 文件",
                )
            }
        }
        itemsIndexed(visible, key = { _, it -> it.key }) { index, entry ->
            if (entry.isDirectory) {
                ContentListItem(
                    modifier = Modifier.groupedCardItem(index, visible.size),
                    selected = false,
                    onClick = { viewModel.enter(entry) },
                    enabled = enabled,
                    colors = ContentListDefaults.plainColors(),
                    contentPadding = rowPadding,
                    leadingContent = {
                        Icon(
                            AppIcons.Folder,
                            contentDescription = null,
                            modifier = Modifier.size(Dimens.iconMd).clearAndSetSemantics {},
                        )
                    },
                    supportingContent = { Text("文件夹", style = ContentListDefaults.supportingStyle) },
                ) {
                    Text(entry.name, style = ContentListDefaults.titleStyle)
                }
            } else {
                val selected = entry.key in state.selected
                val completed = entry.key in state.results && state.results[entry.key] == null
                // 行尾不再放勾选框：单击整行切换选中（整行底色高亮），双击直接下载并打开阅读器
                Box(
                    Modifier
                        .groupedCardItem(index, visible.size)
                        .combinedClickable(
                            enabled = enabled && !completed,
                            onClick = { viewModel.select(entry) },
                            onDoubleClick = { viewModel.downloadOne(entry) },
                        ),
                ) {
                    ContentListItem(
                        selected = selected,
                        colors = ContentListDefaults.colors(),
                        contentPadding = rowPadding,
                        leadingContent = {
                            Icon(
                                AppIcons.Notes,
                                contentDescription = null,
                                modifier = Modifier.size(Dimens.iconMd).clearAndSetSemantics {},
                            )
                        },
                        supportingContent = {
                            val status = state.results[entry.key]
                            Text(
                                when {
                                    completed -> "已下载，未加入书架"
                                    status != null -> status
                                    else -> buildString {
                                        if (entry.size > 0) append(formatBytes(entry.size))
                                        formatDate(entry.lastModified)?.let { d -> if (isNotEmpty()) append(" · ").append(d) else append(d) }
                                        if (isEmpty()) append("双击下载阅读")
                                    }
                                },
                                style = ContentListDefaults.supportingStyle,
                                color = if (status != null && !completed) MiuixTheme.colorScheme.error
                                else if (selected) MiuixTheme.colorScheme.onTertiaryContainer
                                else ContentListDefaults.supportingStyle.color,
                            )
                        },
                    ) {
                        Text(entry.name, style = ContentListDefaults.titleStyle)
                    }
                }
            }
        }
    }
}

/** 面包屑的一级：文件夹图标 + 名称，当前级用主色高亮且不可点，其余可点击跳回。 */
@Composable
private fun BreadcrumbCrumb(
    label: String,
    current: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val color = if (current) MiuixTheme.colorScheme.primary
                else MiuixTheme.colorScheme.onSurfaceVariantSummary
    Row(
        Modifier
            .clickable(enabled = enabled && !current, onClick = onClick)
            .padding(vertical = Dimens.gapXS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            AppIcons.Folder,
            contentDescription = null,
            modifier = Modifier.size(Dimens.iconSm).clearAndSetSemantics {},
            tint = color,
        )
        Spacer(Modifier.width(Dimens.gapXS))
        Text(label, style = MiuixTheme.textStyles.body2, color = color, maxLines = 1)
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var amount = bytes / 1024.0
    var unit = 0
    while (amount >= 1024 && unit < units.lastIndex) {
        amount /= 1024
        unit++
    }
    return String.format(Locale.ROOT, if (amount >= 10) "%.0f %s" else "%.1f %s", amount, units[unit])
}

/** 把 WebDAV 的 HTTP-date 转成 yyyy-MM-dd；解析不出来返回 null。 */
private fun formatDate(raw: String): String? {
    if (raw.isBlank()) return null
    val instant = try {
        ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
    } catch (_: DateTimeParseException) {
        try {
            Instant.parse(raw)
        } catch (_: DateTimeParseException) {
            return null
        }
    }
    return DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(java.time.ZoneId.systemDefault()).format(instant)
}
