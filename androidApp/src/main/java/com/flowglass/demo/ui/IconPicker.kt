package com.flowglass.demo.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle

private const val SetAll = "all"
private const val SetTabler = "tabler"
private const val SetLucide = "lucide"
private const val SetBuiltin = "builtin"
private const val SetRecent = "recent"

private object IconRecents {
    private const val PREFS = "icons"
    private const val KEY = "recent"

    fun read(context: Context): List<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, "")
            .orEmpty()
            .lineSequence()
            .filter { it.isNotBlank() }
            .take(12)
            .toList()

    fun push(context: Context, id: String) {
        val next = (listOf(id) + read(context).filter { it != id }).take(12)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, next.joinToString("\n"))
            .apply()
    }
}

/**
 * Icon picker for command icons. Built-in hand-drawn icons stay as one tab; Tabler and Lucide
 * come from the asset catalog with search, set/category filters and recents.
 */
@Composable
internal fun CommandIconPicker(state: AppState, cmd: Cmd, modifier: Modifier = Modifier, onPicked: () -> Unit) {
    IconPickerContent(
        selectedIconId = cmd.iconId,
        selectedBuiltin = cmd.ic,
        onSelectBuiltin = { ic ->
            state.setIcon(cmd.id, ic)
            onPicked()
        },
        onSelectCatalog = { entry ->
            state.setIconId(cmd.id, entry.id)
            onPicked()
        },
        modifier = modifier,
    )
}

/**
 * Reusable icon picker content for commands, Quick Panels, and Quick Panel slots.
 */
@Composable
internal fun IconPickerContent(
    selectedIconId: String?,
    selectedBuiltin: Ic?,
    onSelectBuiltin: (Ic) -> Unit,
    onSelectCatalog: (IconEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val entries by produceState<List<IconEntry>>(emptyList()) { value = IconCatalog.index(context) }
    var query by rememberSaveable { mutableStateOf("") }
    var setFilter by rememberSaveable { mutableStateOf(SetAll) }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var filledOnly by rememberSaveable { mutableStateOf(false) }
    var recents by remember { mutableStateOf(IconRecents.read(context)) }

    val library = remember(entries, setFilter, category, query, recents, filledOnly) {
        val base = when (setFilter) {
            SetRecent -> recents.mapNotNull { id -> entries.firstOrNull { it.id == id } }
            else -> entries.filter { setFilter == SetAll || it.set == setFilter }
        }
        // Outline is the default; the "实心" chip reveals the filled Tabler set. Recents keep
        // whatever the user actually picked.
        val styled = if (setFilter == SetRecent) base else base.filter {
            if (filledOnly) it.style == "filled" else it.style != "filled"
        }
        styled.filter { (category == null || it.category == category) && it.matches(query) }
    }
    val categories = remember(entries, setFilter, filledOnly) {
        entries.asSequence()
            .filter { setFilter == SetAll || it.set == setFilter }
            .filter { if (filledOnly) it.style == "filled" else it.style != "filled" }
            .map { it.category }
            .distinct()
            .toList()
    }

    // Built-in icons are matched by their enum name, not the asset catalog.
    val builtin = remember(query) {
        CommandIcons.filter { query.isBlank() || it.editorLabel.contains(query.trim(), ignoreCase = true) }
    }

    Column(modifier.fillMaxSize()) {
        if (AppStyle.current == UiStyle.MIUIX) {
            MiuixTextField(
                query,
                { query = it; setFilter = if (setFilter == SetBuiltin) SetAll else setFilter },
                Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = "搜索图标名称、标签或分类",
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                leadingIcon = { LineIcon(Ic.Search, C.Muted, 20.dp) },
            )
        } else {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(Capsule())
                    .background(C.Field)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LineIcon(Ic.Search, C.Muted, 20.dp)
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) T("搜索图标名称、标签或分类", Type.Caption, color = C.Muted)
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it; setFilter = if (setFilter == SetBuiltin) SetAll else setFilter },
                        singleLine = true,
                        textStyle = TextStyle(color = C.OnSurface, fontSize = Type.BodySm),
                        cursorBrush = SolidColor(C.Primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { PickerChip("全部", setFilter == SetAll) { setFilter = SetAll; category = null; filledOnly = false } }
            item { PickerChip("最近", setFilter == SetRecent) { setFilter = SetRecent; category = null; filledOnly = false } }
            item { PickerChip("内置", setFilter == SetBuiltin) { setFilter = SetBuiltin; category = null; filledOnly = false } }
            item { PickerChip("Tabler", setFilter == SetTabler) { setFilter = SetTabler; category = null } }
            item { PickerChip("Lucide", setFilter == SetLucide) { setFilter = SetLucide; category = null; filledOnly = false } }
            if (setFilter == SetAll || setFilter == SetTabler) {
                item { PickerChip("实心", filledOnly) { filledOnly = !filledOnly; category = null } }
            }
        }
        if (setFilter != SetBuiltin && setFilter != SetRecent && categories.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { PickerChip("全部分类", category == null) { category = null } }
                items(categories) { name ->
                    PickerChip(name, category == name) { category = if (category == name) null else name }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        if (setFilter == SetBuiltin) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 2.dp, top = 2.dp, end = 2.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(builtin) { ic ->
                    IconTile(
                        selected = selectedIconId == null && selectedBuiltin == ic,
                        label = ic.editorLabel,
                        onClick = { onSelectBuiltin(ic) },
                    ) { LineIcon(ic, C.OnSurface, 24.dp) }
                }
            }
        } else {
            if (library.isEmpty()) {
                T(
                    if (setFilter == SetRecent) "还没有最近使用的图标" else "没有匹配的图标",
                    Type.Caption,
                    color = C.Muted,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(start = 2.dp, top = 2.dp, end = 2.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(library, key = { it.id }) { entry ->
                        IconTile(
                            selected = selectedIconId == entry.id,
                            label = entry.zh.ifBlank { entry.name.replace('-', ' ') },
                            filled = entry.style == "filled",
                            onClick = {
                                IconRecents.push(context, entry.id)
                                recents = IconRecents.read(context)
                                onSelectCatalog(entry)
                            },
                        ) { CommandGlyph(entry.id, Ic.Bolt, C.OnSurface, 24.dp) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun IconPickerDialog(
    title: String,
    selectedIconId: String?,
    selectedBuiltin: Ic?,
    onSelectBuiltin: (Ic) -> Unit,
    onSelectCatalog: (IconEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .heightIn(min = 420.dp, max = 620.dp)
                .clip(RoundedRectangle(Corners.Sheet))
                .background(C.Card)
                .padding(16.dp),
        ) {
            SheetTopBar(title = title, onClose = onDismiss)
            Spacer(Modifier.height(10.dp))
            IconPickerContent(
                selectedIconId = selectedIconId,
                selectedBuiltin = selectedBuiltin,
                onSelectBuiltin = { ic ->
                    onSelectBuiltin(ic)
                    onDismiss()
                },
                onSelectCatalog = { entry ->
                    onSelectCatalog(entry)
                    onDismiss()
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun PickerChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .heightIn(min = 40.dp)
            .clip(Capsule())
            .background(if (selected) C.PrimarySoft else C.Tonal)
            .pressable { onClick() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        T(label, Type.Caption, if (selected) FontWeight.SemiBold else FontWeight.Medium, if (selected) C.Primary else C.OnSurfaceVar)
    }
}

@Composable
private fun IconTile(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
    filled: Boolean = false,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(72.dp)
            .clip(com.kyant.shapes.RoundedRectangle(Corners.Md))
            .background(if (selected) C.PrimarySoft else C.Tonal)
            .then(if (selected) Modifier.border(1.5.dp, C.Primary, com.kyant.shapes.RoundedRectangle(Corners.Md)) else Modifier)
            .pressable { onClick() }
            .semantics { contentDescription = (if (filled) "实心 " else "") + label },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 3.dp),
        ) {
            content()
            Spacer(Modifier.height(3.dp))
            T(
                label,
                Type.Caption,
                color = if (selected) C.Primary else C.OnSurfaceVar,
                maxLines = 2,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (filled) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 7.dp, end = 7.dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (selected) C.Primary else C.Muted),
            )
        }
    }
}
