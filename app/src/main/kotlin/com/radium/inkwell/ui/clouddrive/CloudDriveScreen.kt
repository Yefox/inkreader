package com.radium.inkwell.ui.clouddrive

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.collect
import com.radium.inkwell.core.webdav.WebDavCertificatePin
import com.radium.inkwell.data.repo.CloudDriveRepository
import com.radium.inkwell.data.repo.CloudEntry
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppFormField
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppLoadingIndicator
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.AppTopBar
import com.radium.inkwell.ui.components.SearchField
import com.radium.inkwell.ui.components.CollectMessages
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.NO_BROWSER_MESSAGE
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.SecondaryButton
import com.radium.inkwell.ui.components.SegmentedChoice
import com.radium.inkwell.ui.components.SettingBlock
import com.radium.inkwell.ui.components.SettingFootnote
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.SettingRow
import com.radium.inkwell.ui.components.SwitchRow
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.rememberAppTopBarScroll
import com.radium.inkwell.ui.components.rememberExternalLinkOpener
import com.radium.inkwell.ui.components.settingsPageColor
import com.radium.inkwell.ui.components.topBarScroll
import com.radium.inkwell.util.LocalNetworkAccess
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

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

    val localNetworkPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> viewModel.onLocalNetworkPermissionResult(granted) }

    val clipboard = LocalClipboard.current
    val context = LocalContext.current

    BackHandler(enabled = state.pathStack.isNotEmpty()) {
        viewModel.navigateTo(state.pathStack.size - 1)
    }

    val pageColor = settingsPageColor()
    val topBarScroll = rememberAppTopBarScroll()
    AppScaffold(
        avoidIme = true,
        modifier = Modifier.topBarScroll(topBarScroll),
        containerColor = pageColor,
        topBar = {
            AppTopBar("网络云盘", topBarScroll, onBack = onBack, containerColor = pageColor) {
                AppIconButton(onClick = viewModel::load, enabled = state.configured && !state.busy) {
                    Icon(AppIcons.Refresh, contentDescription = "刷新")
                }
            }
        },
        snackbarHost = { AppSnackbarHost(snackbar) },
    ) { padding ->
        if (!state.loaded) return@AppScaffold
        Column(Modifier.fillMaxWidth().padding(padding.horizontalOnly())) {
            SettingGroup {
                SegmentedChoice(
                    options = listOf("连接配置", "浏览文件"),
                    selectedIndex = state.tab,
                    onSelect = viewModel::setTab,
                    modifier = Modifier.padding(horizontal = cardMargin(), vertical = Dimens.gapS),
                )
            }
            if (state.tab == 0) {
                ConfigPanel(state, viewModel, clipboard, context, pageColor)
            } else {
                BrowsePanel(state, viewModel)
            }
        }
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
    clipboard: androidx.compose.ui.platform.Clipboard,
    context: android.content.Context,
    pageColor: androidx.compose.ui.graphics.Color,
) {
    Column(Modifier.fillMaxWidth().pageScroll()) {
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
            "云盘使用独立的自备 WebDAV 连接，与官方同步互不影响。可浏览文件夹、下载 txt/epub 直接阅读（默认不加入书架）。",
            modifier = Modifier.padding(horizontal = cardMargin()),
        )
    }
}

@Composable
private fun BrowsePanel(state: CloudDriveUiState, viewModel: CloudDriveViewModel) {
    if (!state.configured) {
        SettingFootnote(
            "尚未配置云盘，请先在「连接配置」里填写地址并测试连接。",
            color = MiuixTheme.colorScheme.error,
        )
        return
    }
    val visible = viewModel.visibleEntries(state)
    val selected = state.entries.filter { !it.isDirectory && it.key in state.selected }
    val enabled = !state.loading && !state.transferring

    Column(Modifier.fillMaxWidth()) {
        // 面包屑：文件夹图标 + 根目录 + › 逐级导航，点击任一级跳回，当前级高亮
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
        // 当前目录搜索：与原生列表页一致的紧凑搜索框（无 label、带搜索图标）
        SearchField(
            value = state.query,
            onValueChange = viewModel::setQuery,
            placeholder = "搜索当前目录…",
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = cardMargin(), vertical = Dimens.gapXS),
        )
        state.error?.let { error ->
            SettingFootnote(error, color = MiuixTheme.colorScheme.error)
            if (state.entries.isEmpty()) {
                AppTextButton("重试", onClick = viewModel::load, modifier = Modifier.padding(horizontal = cardMargin()))
            }
        }
        when {
            state.loading -> Row(
                Modifier.fillMaxWidth().padding(Dimens.gapXL),
                horizontalArrangement = Arrangement.Center,
            ) { AppLoadingIndicator() }

            visible.isEmpty() && state.error == null -> SettingFootnote(
                if (state.query.isNotBlank()) "没有符合条件的文件" else "这个目录里没有文件夹或 txt/epub 文件",
            )

            visible.isNotEmpty() -> {
                val bookRows = visible.filter { !it.isDirectory }
                val allSelected = bookRows.isNotEmpty() && bookRows.all { it.key in state.selected }
                SectionHeaderCompat(
                    title = "共 ${visible.size} 项",
                    trailing = {
                        AppTextButton(
                            if (allSelected) "取消全选" else "全选",
                            onClick = viewModel::selectAll,
                            enabled = enabled,
                        )
                    },
                )
            }
        }

        LazyColumn(Modifier.fillMaxWidth().weight(1f).pageScroll()) {
            itemsIndexed(visible, key = { _, it -> it.key }) { index, entry ->
                if (entry.isDirectory) {
                    ContentListItem(
                        modifier = Modifier.groupedCardItem(index, visible.size),
                        selected = false,
                        onClick = { viewModel.enter(entry) },
                        enabled = enabled,
                        colors = ContentListDefaults.plainColors(),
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
                    val completed = entry.key in state.results && state.results[entry.key] == null
                    ContentListItem(
                        modifier = Modifier.groupedCardItem(index, visible.size),
                        checked = entry.key in state.selected,
                        onCheckedChange = { viewModel.select(entry) },
                        enabled = enabled && !completed,
                        colors = ContentListDefaults.plainColors(),
                        leadingContent = {
                            Icon(
                                AppIcons.Notes,
                                contentDescription = null,
                                modifier = Modifier.size(Dimens.iconMd).clearAndSetSemantics {},
                            )
                        },
                        trailingContent = {
                            Checkbox(
                                state = ToggleableState(entry.key in state.selected),
                                onClick = null,
                                modifier = Modifier.clearAndSetSemantics {},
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
                                        if (isEmpty()) append("点击下载阅读")
                                    }
                                },
                                style = ContentListDefaults.supportingStyle,
                                color = if (status != null && !completed) MiuixTheme.colorScheme.error
                                else ContentListDefaults.supportingStyle.color,
                            )
                        },
                    ) {
                        Text(entry.name, style = ContentListDefaults.titleStyle)
                    }
                }
            }
        }

        // 底部操作条
        if (state.entries.isNotEmpty()) {
            SettingGroup(Modifier.padding(bottom = Dimens.gapS)) {
                SettingBlock {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (state.transferring) "正在下载…" else "已选 ${selected.size} 本",
                            modifier = Modifier.weight(1f),
                            style = MiuixTheme.textStyles.footnote1,
                        )
                        if (state.transferring) {
                            AppLoadingIndicator()
                            AppTextButton("取消", onClick = viewModel::cancelTransfer)
                        } else {
                            PrimaryButton(
                                text = "下载所选",
                                onClick = viewModel::downloadSelected,
                                enabled = selected.isNotEmpty(),
                            )
                        }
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

@Composable
private fun SectionHeaderCompat(title: String, trailing: @Composable (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = cardMargin(), vertical = Dimens.gapXS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, modifier = Modifier.weight(1f), style = MiuixTheme.textStyles.body2)
        trailing?.invoke()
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
