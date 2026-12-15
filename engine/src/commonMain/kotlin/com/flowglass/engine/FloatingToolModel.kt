package com.flowglass.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Serializable
enum class FloatingToolLayout(val label: String) {
    HORIZONTAL("横向"),
    VERTICAL("纵向"),
    GRID("网格"),
}

@Serializable
data class FloatingToolAppearance(
    /** "theme" | "light" | "dark" | "translucent" */
    val style: String = "theme",
    /** 30..100 */
    val opacityPercent: Int = 92,
    /** "compact" | "medium" | "large" */
    val size: String = "medium",
    /** "pill" | "rounded" | "square" */
    val cornerStyle: String = "rounded",
    val showLabel: Boolean = true,
    /** "primary" | "good" | "warn" | "bad" */
    val accentTone: String = "primary",
    val showDragHandle: Boolean = true,
) {
    fun sanitized(): FloatingToolAppearance = copy(
        style = if (style in VALID_STYLES) style else "theme",
        opacityPercent = opacityPercent.coerceIn(MIN_OPACITY, MAX_OPACITY),
        size = if (size in VALID_SIZES) size else "medium",
        cornerStyle = if (cornerStyle in VALID_CORNERS) cornerStyle else "rounded",
        accentTone = if (accentTone in VALID_TONES) accentTone else "primary",
    )

    companion object {
        const val MIN_OPACITY = 30
        const val MAX_OPACITY = 100
        val VALID_STYLES = setOf("theme", "light", "dark", "translucent")
        val VALID_SIZES = setOf("compact", "medium", "large")
        val VALID_CORNERS = setOf("pill", "rounded", "square")
        val VALID_TONES = setOf("primary", "good", "warn", "bad")
    }
}

@Serializable
data class FloatingToolBehavior(
    val draggable: Boolean = true,
    val edgeSnap: Boolean = false,
    val closeOnTap: Boolean = false,
    val closeOnLongPress: Boolean = false,
    val initialXPercent: Int = 85,
    val initialYPercent: Int = 55,
    /** 0 means stay open until explicitly closed via `action.close_floating_tool`. */
    val autoCloseSeconds: Int = 0,
) {
    fun sanitized(): FloatingToolBehavior = copy(
        initialXPercent = initialXPercent.coerceIn(0, 100),
        initialYPercent = initialYPercent.coerceIn(0, 100),
        autoCloseSeconds = autoCloseSeconds.coerceIn(0, MAX_AUTO_CLOSE_SECONDS),
    )

    companion object {
        const val MAX_AUTO_CLOSE_SECONDS = 3_600
    }
}

@Serializable
data class FloatingToolButton(
    val id: String,
    val label: String = "按钮",
    val iconId: String? = null,
    val fallbackIc: String = "Bolt",
    /** "default" | "primary" | "good" | "warn" | "bad" */
    val tone: String = "default",
    val tapActions: List<RuleComponent> = emptyList(),
    val longPressActions: List<RuleComponent> = emptyList(),
) {
    fun sanitized(index: Int): FloatingToolButton = copy(
        id = id.trim().ifEmpty { "btn_${index + 1}" }.take(64),
        label = label.trim().take(MAX_LABEL_LENGTH),
        iconId = iconId?.trim()?.takeIf { it.isNotEmpty() },
        fallbackIc = fallbackIc.trim().ifEmpty { "Bolt" },
        tone = if (tone in VALID_BUTTON_TONES) tone else "default",
        tapActions = tapActions.take(MAX_ACTIONS_PER_TRIGGER),
        longPressActions = longPressActions.take(MAX_ACTIONS_PER_TRIGGER),
    )

    companion object {
        const val MAX_LABEL_LENGTH = 48
        const val MAX_ACTIONS_PER_TRIGGER = 30
        val VALID_BUTTON_TONES = setOf("default", "primary", "good", "warn", "bad")
    }
}

@Serializable
data class FloatingToolSpec(
    val version: Int = CURRENT_VERSION,
    val layout: FloatingToolLayout = FloatingToolLayout.HORIZONTAL,
    val columns: Int = 3,
    val appearance: FloatingToolAppearance = FloatingToolAppearance(),
    val behavior: FloatingToolBehavior = FloatingToolBehavior(),
    val buttons: List<FloatingToolButton> = listOf(defaultButton(1)),
) {
    fun sanitized(): FloatingToolSpec {
        val cleanButtons = buttons
            .take(MAX_BUTTONS)
            .mapIndexed { idx, btn -> btn.sanitized(idx) }
            .ifEmpty { listOf(defaultButton(1)) }
        return copy(
            version = CURRENT_VERSION,
            columns = columns.coerceIn(MIN_COLUMNS, MAX_COLUMNS),
            appearance = appearance.sanitized(),
            behavior = behavior.sanitized(),
            buttons = cleanButtons,
        )
    }

    companion object {
        const val CURRENT_VERSION = 1
        const val MIN_COLUMNS = 2
        const val MAX_COLUMNS = 5
        const val MAX_BUTTONS = 24

        fun defaultButton(number: Int): FloatingToolButton = FloatingToolButton(
            id = "btn_$number",
            label = "按钮 $number",
            fallbackIc = "Bolt",
        )
    }
}

object FloatingToolCodec {
    const val SHOW_TYPE_ID = "action.show_floating_tool"
    const val CLOSE_TYPE_ID = "action.close_floating_tool"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(spec: FloatingToolSpec): String =
        json.encodeToString(FloatingToolSpec.serializer(), spec.sanitized())

    fun decode(raw: String): FloatingToolSpec =
        json.decodeFromString(FloatingToolSpec.serializer(), raw).sanitized()

    fun decodeOrDefault(raw: String?): FloatingToolSpec {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return FloatingToolSpec()
        return runCatching { decode(trimmed) }.getOrDefault(FloatingToolSpec())
    }

    /**
     * Validates nested tap/long-press actions. Container flow blocks (`if`/`loop`/`foreach`/`switch`)
     * and self-nested `action.show_floating_tool` are disallowed to keep editing crisp and prevent
     * unbounded recursion.
     */
    fun validate(spec: FloatingToolSpec, registry: ComponentRegistry): List<String> {
        val errors = mutableListOf<String>()
        if (spec.buttons.isEmpty()) {
            errors += "至少需要保留一个按钮"
        }
        if (spec.buttons.size > FloatingToolSpec.MAX_BUTTONS) {
            errors += "按钮数量不能超过 ${FloatingToolSpec.MAX_BUTTONS} 个"
        }
        fun checkList(buttonLabel: String, triggerName: String, actions: List<RuleComponent>) {
            if (actions.size > FloatingToolButton.MAX_ACTIONS_PER_TRIGGER) {
                errors += "「$buttonLabel」的${triggerName}动作不能超过 ${FloatingToolButton.MAX_ACTIONS_PER_TRIGGER} 步"
            }
            for (action in actions) {
                if (action.type == SHOW_TYPE_ID) {
                    errors += "「$buttonLabel」的${triggerName}不支持嵌套「显示悬浮工具」"
                    continue
                }
                val meta = registry.find(action.type)
                if (meta != null && meta.block?.container == true) {
                    errors += "「$buttonLabel」的${triggerName}不支持流程容器块「${meta.name}」，请通过「执行另一条指令」调用"
                }
                if (meta != null) {
                    for (paramSpec in meta.params) {
                        val value = action.params[paramSpec.key] ?: continue
                        runCatching { ParameterCodec.validate(paramSpec, value) }.onFailure { err ->
                            errors += "「$buttonLabel」中「${meta.name}」参数无效：${err.message.orEmpty()}"
                        }
                    }
                }
            }
        }
        spec.buttons.forEachIndexed { index, button ->
            val label = button.label.ifBlank { "按钮 ${index + 1}" }
            checkList(label, "单击", button.tapActions)
            checkList(label, "长按", button.longPressActions)
        }
        return errors
    }

    /**
     * Expands `{var}` references inside visible button labels at field level so variable values
     * containing quotes or newlines can never break JSON syntax.
     */
    fun expandDisplayLabels(spec: FloatingToolSpec, variables: Map<String, Any?>): FloatingToolSpec {
        if (variables.isEmpty()) return spec
        return spec.copy(
            buttons = spec.buttons.map { button ->
                button.copy(label = ParamTemplate.expand(button.label, variables, ParamExpansion.PLAIN))
            },
        )
    }

    /** Rewrites `{var}` tokens inside button labels and nested tap/long-press action parameters. */
    fun rewriteVariables(spec: FloatingToolSpec, rewriteText: (String) -> String): FloatingToolSpec {
        fun rewriteElement(el: JsonElement): JsonElement = when (el) {
            is JsonPrimitive -> if (el.isString) JsonPrimitive(rewriteText(el.content)) else el
            is JsonArray -> JsonArray(el.map(::rewriteElement))
            is JsonObject -> JsonObject(el.mapValues { (_, v) -> rewriteElement(v) })
        }
        fun rewriteComponent(c: RuleComponent): RuleComponent = c.copy(
            params = c.params.mapValues { (_, v) -> rewriteElement(v) },
        )
        return spec.copy(
            buttons = spec.buttons.map { btn ->
                btn.copy(
                    label = rewriteText(btn.label),
                    tapActions = btn.tapActions.map(::rewriteComponent),
                    longPressActions = btn.longPressActions.map(::rewriteComponent),
                )
            },
        )
    }

    /** Concise single-line summary for task rows and golden display strings. */
    fun summaryText(tag: String, spec: FloatingToolSpec): String {
        val cleanTag = tag.trim().ifEmpty { "默认" }
        return "$cleanTag · ${spec.buttons.size} 个按钮 · ${spec.layout.label}"
    }
}
