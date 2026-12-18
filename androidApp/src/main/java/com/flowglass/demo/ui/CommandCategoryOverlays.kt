package com.flowglass.demo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CategoryCreateOverlay(state: AppState) {
    val auto = state.categoryCreatingAuto ?: return
    var text by rememberSaveable(auto) { mutableStateOf("") }
    var error by remember(auto) { mutableStateOf<String?>(null) }
    var busy by remember(auto) { mutableStateOf(false) }
    val runtime = AppRuntime.of(LocalContext.current)
    val scope = rememberCoroutineScope()
    fun close() { if (!busy) state.categoryCreatingAuto = null }
    fun confirm() {
        if (busy) return
        error = categoryNameProblem(text, auto, state.engineUi.categories)
        if (error != null) return
        val category = newCategory(auto, text)
        busy = true
        scope.launch {
            try {
                runtime.commitCategoryEdit(state, CategoryEdit.Add(category))
                state.categoryCreatingAuto = null
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { error = "分类未保存：${failure.message.orEmpty()}" }
            finally { busy = false }
        }
    }
    BackHandler { close() }
    CategoryModal("新建分类", ::close) {
        T(if (auto) "自动指令分类" else "一键指令分类", Type.Label, color = C.Muted)
        if (AppStyle.current.usesFlatControls) {
            ThemedTextField(
                text, { text = it; error = null },
                Modifier.fillMaxWidth().testTag("category-name"),
                enabled = !busy,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                onDone = { confirm() },
            )
        } else {
            BasicTextField(text, { text = it; error = null },
                Modifier.fillMaxWidth().testTag("category-name").clip(RoundedRectangle(Corners.Md))
                    .background(C.Field).padding(16.dp),
                enabled = !busy, singleLine = true,
                textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Field),
                cursorBrush = SolidColor(C.Primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { confirm() }),
            )
        }
        T("最多64个字符；新建后保持当前筛选", Type.Caption, color = C.Muted)
        error?.let { T(it, Type.Label, color = C.Bad, modifier = Modifier.testTag("category-error")) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CategoryButton("取消", "category-cancel", !busy, Modifier.weight(1f), onClick = ::close)
            CategoryButton(if (busy) "正在保存…" else "确定", "category-confirm", !busy, Modifier.weight(1f), primary = true, onClick = ::confirm)
        }
    }
}

@Composable
internal fun CategoryAssignmentOverlay(state: AppState) {
    val id = state.categoryAssigningId ?: return
    val command = state.find(id)
    if (command == null) {
        LaunchedEffect(id) { state.categoryAssigningId = null }
        return
    }
    val runtime = AppRuntime.of(LocalContext.current)
    val scope = rememberCoroutineScope()
    var busy by remember(id) { mutableStateOf(false) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    fun close() { if (!busy) state.categoryAssigningId = null }
    fun assign(categoryId: String?) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                runtime.commitCategoryEdit(state, CategoryEdit.Assign(id, categoryId))
                state.categoryAssigningId = null
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { error = "分类未保存：${failure.message.orEmpty()}" }
            finally { busy = false }
        }
    }
    BackHandler { close() }
    CategoryModal("设置分类", ::close) {
        T(command.title, Type.BodySm, color = C.OnSurfaceVar, maxLines = 2)
        CategoryButton("未分类", "category-assign-none", !busy, Modifier.fillMaxWidth(),
            primary = command.userCategoryId == null) { assign(null) }
        state.categories(command.auto).forEach { category ->
            CategoryButton(category.name, "category-assign-${category.id}", !busy, Modifier.fillMaxWidth(),
                primary = command.userCategoryId == category.id) { assign(category.id) }
        }
        if (busy) T("正在保存…", Type.Label, color = C.Muted)
        error?.let { T(it, Type.Label, color = C.Bad, modifier = Modifier.testTag("category-error")) }
        CategoryButton("取消", "category-assign-cancel", !busy, Modifier.fillMaxWidth(), onClick = ::close)
    }
}

@Composable
private fun CategoryModal(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().imePadding()) {
        Box(Modifier.fillMaxSize().background(C.Scrim).pointerInput(close) { detectTapGestures { close() } })
        Column(Modifier.align(Alignment.Center).padding(24.dp).widthIn(max = 420.dp).fillMaxWidth()
            .clip(RoundedRectangle(Corners.Sheet)).background(C.Card).pointerInput(Unit) { detectTapGestures { } }
            .verticalScroll(rememberScrollState()).padding(Compact.PageInset),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            T(title, Type.Title, FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun CategoryButton(label: String, tag: String, enabled: Boolean, modifier: Modifier = Modifier,
    primary: Boolean = false, onClick: () -> Unit) {
    Box(modifier.heightIn(min = 48.dp).clip(Capsule()).background(if (primary) C.Primary else C.Tonal)
        .testTag(tag).semantics { contentDescription = label; role = Role.Button }
        .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center) {
        T(label, Type.Body, FontWeight.SemiBold, if (primary) C.OnPrimary else C.OnSurfaceVar, maxLines = 1)
    }
}
