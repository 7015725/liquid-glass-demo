package com.flowglass.demo.design

import com.flowglass.demo.system.exec.ActionLayers
import com.flowglass.demo.system.trigger.SystemHookSubscriptions
import com.flowglass.demo.system.trigger.TriggerLayers
import com.flowglass.demo.ui.SettingsPage
import com.flowglass.demo.ui.UiStyle
import com.flowglass.demo.xposed.HookSpec
import com.flowglass.demo.xposed.SystemHookCandidates
import com.flowglass.demo.xposed.systemui.SystemUiHookCandidates
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ComponentKind
import com.flowglass.engine.ComponentMeta
import com.flowglass.engine.ExecutionLayer
import com.flowglass.engine.OutputCatalog
import com.flowglass.engine.trigger.SystemActionWhitelist
import com.flowglass.engine.trigger.TriggerTypes
import java.io.File
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 读取编译后的真实注册表，导出/校验 `.github/architecture-manifest.json` 的 `semantic` 段。
 * 纯 JUnit 4，无 Robolectric 启动开销；结构段与渲染索引由 `.github/scripts/architecture_manifest.py` 同步。
 *
 * 刷新：`FLOWGLASS_ARCH_MANIFEST_UPDATE=1 ./gradlew :androidApp:testDebugUnitTest
 * --tests "com.flowglass.demo.design.ArchitectureManifestSyncTest" --no-configuration-cache`
 * 然后运行 `python3 .github/scripts/architecture_manifest.py --sync`。
 */
class ArchitectureManifestSyncTest {
    private val prettyJson = Json { prettyPrint = true }

    private val repoRoot: File by lazy {
        val cwd = System.getProperty("user.dir") ?: "."
        generateSequence(File(cwd).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").exists() }
    }
    private val manifestFile: File by lazy { File(repoRoot, ".github/architecture-manifest.json") }

    @Test
    fun semanticManifestMatchesCompiledRegistries() {
        val semantic = semanticJson()
        if (System.getenv("FLOWGLASS_ARCH_MANIFEST_UPDATE") == "1") {
            writeSemantic(semantic)
            println("已写入 .github/architecture-manifest.json 的 semantic 段；请运行 python3 .github/scripts/architecture_manifest.py --sync")
            return
        }
        assertTrue("缺少 .github/architecture-manifest.json，请运行导出与同步脚本", manifestFile.isFile)
        val root = Json.parseToJsonElement(manifestFile.readText()).jsonObject
        val actual = root["semantic"] as? JsonObject
            ?: error(".github/architecture-manifest.json 缺少 semantic 对象")
        val diffs = describeDiff(semantic, actual)
        assertTrue(
            "架构语义清单与编译期注册表不一致：\n${diffs.joinToString("\n").take(4000)}\n" +
                "刷新：FLOWGLASS_ARCH_MANIFEST_UPDATE=1 ./gradlew :androidApp:testDebugUnitTest " +
                "--tests \"com.flowglass.demo.design.ArchitectureManifestSyncTest\" --no-configuration-cache && " +
                "python3 .github/scripts/architecture_manifest.py --sync",
            diffs.isEmpty(),
        )
    }

    @Test
    fun compiledSupportsLayersAgreeWithHostRegistries() {
        for (meta in BuiltInComponents.all) {
            val layers = meta.supports.map { it.layer }.toSet()
            when {
                meta.kind == ComponentKind.TRIGGER -> meta.supports.forEach { support ->
                    assertTrue(
                        "触发器 ${meta.typeId} 声明了 ${support.layer} 但 TriggerLayers 无实现",
                        TriggerLayers.hasImplementation(meta.typeId, support.layer),
                    )
                }
                meta.kind == ComponentKind.ACTION && meta.block == null -> for (layer in ExecutionLayer.entries) {
                    assertEquals(
                        "动作 ${meta.typeId} 的 $layer 声明与 ActionLayers 不一致",
                        layer in layers,
                        ActionLayers.hasImplementation(meta.typeId, layer),
                    )
                }
            }
        }
    }

    private fun semanticJson(): JsonObject = buildJsonObject {
        put("themes", buildJsonArray {
            UiStyle.entries.forEach { style ->
                add(buildJsonObject {
                    put("id", style.name)
                    put("label", style.label)
                    put("specDoc", when (style) {
                        UiStyle.GLASS -> "docs/themes/liquid-glass.md"
                        UiStyle.MIUIX -> "docs/themes/miuix.md"
                        UiStyle.COUI -> "docs/themes/coui.md"
                    })
                })
            }
        })

        val components = BuiltInComponents.all.sortedWith(
            compareBy<ComponentMeta>(
                { when (it.kind) { ComponentKind.TRIGGER -> 0; ComponentKind.CONDITION -> 1; ComponentKind.ACTION -> 2 } },
                { if (it.block == null) 0 else 1 },
                { it.typeId },
            ),
        )
        val componentPermissions = components.associate { meta ->
            meta.typeId to (meta.permissions + meta.supports.flatMap { it.permissions }).distinct().sorted()
        }
        put("components", buildJsonArray {
            for (meta in components) {
                add(buildJsonObject {
                    put("typeId", meta.typeId)
                    put("name", meta.name)
                    put("kind", meta.kind.name)
                    put("category", meta.category)
                    putNullable("block", meta.block?.name)
                    put("layers", buildJsonArray { meta.supports.forEach { add(it.layer.name) } })
                    put("permissions", buildJsonArray { componentPermissions.getValue(meta.typeId).forEach { add(it) } })
                    putNullable("triggerSource", if (meta.kind == ComponentKind.TRIGGER) TriggerTypes.sourceOf(meta.typeId)?.name else null)
                    putNullable(
                        "hookFamily",
                        (SystemHookSubscriptions.familyOf(meta.typeId)
                            ?: SystemHookSubscriptions.conditionFamilyOf(meta.typeId))?.name,
                    )
                    put("systemSideSupported", SystemActionWhitelist.supports(meta.typeId))
                    put("outputCount", OutputCatalog.allOutputs(meta).size)
                })
            }
        })

        val hooks = (SystemHookCandidates.allSpecs().map { "system_server" to it } +
            SystemUiHookCandidates.all.map { "com.android.systemui" to it })
            .sortedWith(compareBy({ it.first }, { it.second.family.ordinal }, { it.second.label }))
        put("hooks", buildJsonArray {
            for ((process, spec) in hooks) add(hookJson(process, spec))
        })

        val permissionDefs = parsePermissions()
        put("permissions", buildJsonArray {
            for (perm in permissionDefs) {
                add(buildJsonObject {
                    put("key", perm.key)
                    put("name", perm.name)
                    put("required", perm.required)
                    put("usedBy", buildJsonArray {
                        components.filter { perm.key in componentPermissions.getValue(it.typeId) }
                            .forEach { add(it.typeId) }
                    })
                })
            }
        })

        put("settingsRoutes", buildJsonArray {
            for (route in settingsRoutes()) add(route)
        })
    }

    private fun JsonObjectBuilder.putNullable(key: String, value: String?) {
        if (value == null) put(key, JsonNull) else put(key, value)
    }

    private fun hookJson(process: String, spec: HookSpec): JsonObject = buildJsonObject {
        put("process", process)
        put("label", spec.label)
        put("family", spec.family.name)
        put("className", spec.className)
        put("methodName", spec.methodName)
        put("intent", spec.intent.name)
        put("interceptAllowed", spec.interceptAllowed)
    }

    private data class PermissionDef(val key: String, val name: String, val required: Boolean)

    private fun parsePermissions(): List<PermissionDef> {
        val file = File(repoRoot, "androidApp/src/main/java/com/flowglass/demo/system/Perms.kt")
        val text = file.readText()
        val regex = Regex(
            """PermItem\(\s*"([^"]+)"\s*,\s*Ic\.\w+\s*,\s*"([^"]+)"\s*,\s*"[^"]*"\s*,\s*(true|false)""",
            RegexOption.DOT_MATCHES_ALL,
        )
        return regex.findAll(text).map {
            PermissionDef(it.groupValues[1], it.groupValues[2], it.groupValues[3].toBoolean())
        }.toList()
    }

    private fun settingsRoutes(): List<JsonObject> {
        val fields = SettingsPage::class.java.declaredFields
            .filter {
                Modifier.isStatic(it.modifiers) &&
                    it.type == Int::class.javaPrimitiveType &&
                    !it.name.startsWith("$")
            }
            .onEach { it.isAccessible = true }
            .map { it.name to it.getInt(null) }
            .sortedWith(compareBy({ it.second }, { it.first }))
        return fields.map { (name, id) ->
            buildJsonObject {
                put("id", id)
                put("name", name)
                put("title", SettingsPage.title(id))
                put("parent", SettingsPage.parentOf(id))
                put("depth", SettingsPage.depth(id))
                put("restorable", SettingsPage.isRestorable(id))
            }
        }
    }

    private fun writeSemantic(semantic: JsonObject) {
        val skeleton = if (manifestFile.isFile) {
            Json.parseToJsonElement(manifestFile.readText()).jsonObject
        } else {
            buildJsonObject {
                put("schemaVersion", 1)
                put("comment", "由 ArchitectureManifestSyncTest (FLOWGLASS_ARCH_MANIFEST_UPDATE=1) 与 .github/scripts/architecture_manifest.py --sync 生成，禁止手改。")
                put("modules", JsonArray(emptyList()))
                put("packages", JsonArray(emptyList()))
                put("registries", JsonArray(emptyList()))
                put("docs", buildJsonObject {
                    put("total", 0)
                    put("files", JsonArray(emptyList()))
                })
            }
        }
        val updated = JsonObject(skeleton + ("semantic" to semantic))
        val text = prettyJson.encodeToString(JsonObject.serializer(), updated) + "\n"
        manifestFile.parentFile?.mkdirs()
        val tmp = File(manifestFile.parentFile, ".architecture-manifest.json.tmp")
        tmp.writeText(text)
        try {
            Files.move(
                tmp.toPath(), manifestFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            Files.move(tmp.toPath(), manifestFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun describeDiff(expected: JsonElement, actual: JsonElement, path: String = "$"): List<String> {
        val out = mutableListOf<String>()
        when {
            expected is JsonObject && actual is JsonObject -> {
                for (key in (expected.keys + actual.keys).sorted()) {
                    val exp = expected[key]
                    val act = actual[key]
                    when {
                        exp == null -> out += "$path.$key 未在期望结果中（manifest 多出）"
                        act == null -> out += "$path.$key 缺少（manifest 需补齐）"
                        else -> out += describeDiff(exp, act, "$path.$key")
                    }
                }
            }
            expected is JsonArray && actual is JsonArray -> {
                if (expected.size != actual.size) {
                    out += "$path 数量不同：expected=${expected.size} actual=${actual.size}"
                }
                for (i in 0 until minOf(expected.size, actual.size)) {
                    out += describeDiff(expected[i], actual[i], "$path[$i]")
                }
            }
            expected is JsonPrimitive && actual is JsonPrimitive && expected.isString != actual.isString -> {
                out += "$path 类型不同：expected=$expected actual=$actual"
            }
            expected != actual -> out += "$path 不同：expected=$expected actual=$actual"
        }
        return out
    }
}
