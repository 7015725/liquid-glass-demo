package com.flowglass.demo.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flowglass.demo.system.ext.ExtensionCatalog
import com.flowglass.demo.system.ext.ExtensionPackManager
import com.flowglass.demo.system.ext.ExtensionVerifier
import com.flowglass.demo.system.ext.InstalledExtensionInfo
import com.flowglass.demo.system.ext.OfficialPackSpec
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Pure-flat Settings subpage (`SettingsPage.Extensions`) for managing signed `.fgpack`
 * on-demand extension packs (offline OCR and offline speech) across all three themes.
 */
@Composable
internal fun ExtensionManagerPage() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember(context) { ExtensionPackManager.of(context) }

    var installed by remember { mutableStateOf(manager.listInstalled()) }
    var busyPackId by remember { mutableStateOf<String?>(null) }
    var downloadProgress by remember { mutableStateOf(0f) }
    var pendingDeletePack by remember { mutableStateOf<InstalledExtensionInfo?>(null) }

    fun refresh() {
        installed = manager.listInstalled()
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busyPackId = "__import__"
            val outcome = withContext(Dispatchers.IO) {
                val tmp = File(context.cacheDir, "import_${System.nanoTime()}.fgpack")
                try {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        tmp.outputStream().use { output -> input.copyTo(output) }
                    } ?: return@withContext ExtensionVerifier.VerifyOutcome.Invalid("无法读取所选扩展包文件")
                    manager.installFromArchive(tmp)
                } finally {
                    runCatching { tmp.delete() }.getOrNull()
                }
            }
            busyPackId = null
            refresh()
            when (outcome) {
                is ExtensionVerifier.VerifyOutcome.Valid ->
                    AppFeedback.show("已安装扩展包：${outcome.manifest.displayName}（${outcome.manifest.version}）")
                is ExtensionVerifier.VerifyOutcome.Invalid ->
                    AppFeedback.show(outcome.reason)
            }
        }
    }

    fun startDownload(spec: OfficialPackSpec) {
        if (busyPackId != null) return
        scope.launch {
            busyPackId = spec.packId
            downloadProgress = 0f
            val outcome = withContext(Dispatchers.IO) {
                manager.downloadAndInstall(spec) { p -> downloadProgress = p }
            }
            busyPackId = null
            refresh()
            when (outcome) {
                is ExtensionVerifier.VerifyOutcome.Valid ->
                    AppFeedback.show("已安装：${outcome.manifest.displayName}")
                is ExtensionVerifier.VerifyOutcome.Invalid ->
                    AppFeedback.show(outcome.reason)
            }
        }
    }

    val installedById = remember(installed) { installed.associateBy { it.manifest.packId } }
    var section = 0

    Column(Modifier.fillMaxWidth().testTag("extension-manager-page")) {
        GroupTitle("官方按需扩展包", section++)
        GroupCard(section++) { _ ->
            ExtensionCatalog.officialPacks.forEachIndexed { idx, spec ->
                val current = installedById[spec.packId]
                val isBusy = busyPackId == spec.packId
                val divider = idx < ExtensionCatalog.officialPacks.lastIndex
                val statusSub = buildString {
                    append(spec.summary)
                    if (current != null) {
                        append(" · 已安装 ${current.manifest.version}（${formatPackSize(current.totalBytes)}）")
                    } else {
                        append(" · ${spec.approxSizeLabel}")
                    }
                }
                ListRow(
                    Row1(
                        ic = if (spec.packId == ExtensionCatalog.PACK_OCR_RAPID) Ic.Search else Ic.Bell,
                        label = spec.displayName,
                        sub = statusSub,
                    ),
                    divider = divider,
                ) {
                    if (current != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            T("已安装", Type.Label, FontWeight.SemiBold, C.GoodText, maxLines = 1)
                            DeleteItemButton(
                                label = "卸载 ${spec.displayName}",
                                enabled = busyPackId == null,
                            ) {
                                pendingDeletePack = current
                            }
                        }
                    } else {
                        val label = if (isBusy) {
                            val pct = (downloadProgress * 100).toInt().coerceIn(0, 100)
                            if (pct > 0) "$pct%" else "下载中…"
                        } else {
                            "下载"
                        }
                        StatusPillButton(
                            text = label,
                            primary = true,
                            enabled = busyPackId == null,
                        ) { startDownload(spec) }
                    }
                }
            }
        }

        GroupTitle("本地离线导入", section++)
        GroupCard(section++) { _ ->
            ListRow(
                Row1(
                    ic = Ic.Share,
                    label = "导入本地 .fgpack 扩展包",
                    sub = "导入前将自动校验 ECDSA P-256 签名、SHA-256 与 16 KB 页对齐",
                    onClick = if (busyPackId == null) {
                        { importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }
                    } else {
                        null
                    },
                ),
                divider = false,
            ) {
                StatusPillButton(
                    text = if (busyPackId == "__import__") "校验中…" else "选择文件",
                    primary = false,
                    enabled = busyPackId == null,
                ) {
                    importLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                }
            }
        }

        val customInstalled = installed.filter { ExtensionCatalog.find(it.manifest.packId) == null }
        if (customInstalled.isNotEmpty()) {
            GroupTitle("其他已安装扩展包", section++)
            GroupCard(section++) { _ ->
                customInstalled.forEachIndexed { idx, info ->
                    ListRow(
                        Row1(
                            ic = Ic.Layers,
                            label = info.manifest.displayName,
                            sub = "${info.manifest.packId} · ${info.manifest.version} · ${formatPackSize(info.totalBytes)}",
                        ),
                        divider = idx < customInstalled.lastIndex,
                    ) {
                        DeleteItemButton(
                            label = "卸载 ${info.manifest.displayName}",
                            enabled = busyPackId == null,
                        ) {
                            pendingDeletePack = info
                        }
                    }
                }
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Compact.PageInset, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            T(
                "扩展包仅按需下载至应用私有目录，加载前强制验证数字签名、文件哈希、arm64-v8a 与 16 KB ELF 对齐，并以只读方式挂载；未安装时主包保持精简体积。",
                Type.Caption,
                color = C.Muted,
            )
        }
        Spacer(Modifier.height(8.dp))
    }

    val target = pendingDeletePack
    AppDialog(
        show = target != null,
        onDismissRequest = { pendingDeletePack = null },
    ) {
        if (target != null) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedRectangle(Corners.Dialog))
                    .background(C.Card)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                T("卸载扩展包？", Type.Title, FontWeight.SemiBold)
                T(
                    "将删除「${target.manifest.displayName}」（释放 ${formatPackSize(target.totalBytes)}）。依赖该扩展包的指令将暂时不可用，随时可重新下载。",
                    Type.BodySm,
                    color = C.OnSurfaceVar,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    StatusPillButton("取消", primary = false) { pendingDeletePack = null }
                    StatusPillButton("确认卸载", primary = true, danger = true) {
                        val id = target.manifest.packId
                        val name = target.manifest.displayName
                        pendingDeletePack = null
                        scope.launch {
                            withContext(Dispatchers.IO) { manager.uninstall(id) }
                            refresh()
                            AppFeedback.show("已卸载扩展包：$name")
                        }
                    }
                }
            }
        }
    }
}

private fun formatPackSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(java.util.Locale.US, "%.1f KB", kb)
    return String.format(java.util.Locale.US, "%.1f MB", kb / 1024.0)
}
