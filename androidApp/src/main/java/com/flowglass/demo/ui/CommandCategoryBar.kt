package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flowglass.engine.CommandCategory
import com.kyant.shapes.Capsule

/** Page-local horizontal user categories. Never changes the shared catalog FilterChips. */
@Composable
internal fun CommandCategoryBar(
    categories: List<CommandCategory>,
    selectedId: String?,
    auto: Boolean,
    onCreateCategory: (() -> Unit)? = null,
    onSelect: (String?) -> Unit,
) {
    val page = if (auto) "auto" else "onetap"
    val density = LocalDensity.current
    val scroll = rememberScrollState()
    val items = listOf(null to "全部") + categories.map { it.id to it.name }
    // Page-local blue/white selection; do not change the global dark palette.
    val selectedBackground = if (C.dark) C.InversePrimary else C.Primary
    val selectedForeground = if (C.dark) LightPalette.onPrimary else C.OnPrimary
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("category-bar-$page")) {
        val minWidth = (56f * density.fontScale.coerceAtLeast(1f)).dp
        val slot = ((maxWidth - 24.dp) / 5).coerceAtLeast(minWidth)
        val fixed = items.size >= 5
        Row(
            Modifier.fillMaxWidth().horizontalScroll(scroll),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEach { (id, name) ->
                key(id ?: "all") {
                    val selected = id == selectedId
                    val reveal = remember { BringIntoViewRequester() }
                    LaunchedEffect(selected) {
                        // Measure the real item, including variable-width long names. Run only
                        // on entry/selection, never on catalog append or the user's scroll.
                        if (selected) {
                            withFrameNanos { }; withFrameNanos { }
                            reveal.bringIntoView()
                        }
                    }
                    Box((if (fixed) Modifier.width(slot) else Modifier.widthIn(min = minWidth, max = 180.dp))
                        .heightIn(min = 48.dp).clip(Capsule()).background(if (selected) selectedBackground else C.Card)
                        .bringIntoViewRequester(reveal)
                        .testTag("category-$page-${id ?: "all"}")
                        .semantics { this.selected = selected; contentDescription = name; role = Role.Tab }
                        .pressable(0.95f) { onSelect(id) }.padding(horizontal = 8.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center) {
                        T(name, 14.sp, if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            if (selected) selectedForeground else C.OnSurfaceVar, maxLines = 1)
                    }
                }
            }
            if (categories.isEmpty() && onCreateCategory != null) {
                Row(
                    Modifier
                        .heightIn(min = 48.dp)
                        .clip(Capsule())
                        .background(C.Card)
                        .pressable(0.95f) { onCreateCategory() }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LineIcon(Ic.Plus, C.Muted, 15.dp)
                    Spacer(Modifier.width(4.dp))
                    T("新建分类", Type.Label, FontWeight.Medium, C.OnSurfaceVar, maxLines = 1)
                }
            }
        }
    }
}
