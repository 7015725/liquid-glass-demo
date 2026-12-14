package com.flowglass.demo.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class IconEntry(
    val id: String,
    val set: String,
    val name: String,
    val style: String = "outline",
    val category: String = "其他",
    val tags: String = "",
    val zh: String = "",
) {
    fun matches(query: String): Boolean {
        if (query.isBlank()) return true
        val q = query.trim().lowercase()
        return name.lowercase().contains(q) || zh.contains(q) ||
            tags.lowercase().contains(q) || category.contains(q)
    }
}

/**
 * Asset-backed icon catalog. The index (metadata) is parsed once for the picker; path data is
 * sharded by first letter so rendering a command only reads a ~100 KB shard, never the whole set.
 */
object IconCatalog {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    @Volatile private var index: List<IconEntry>? = null
    private val shards = LinkedHashMap<String, Map<String, List<String>>>()
    private val vectors = object : LinkedHashMap<String, ImageVector>(96, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageVector>?) = size > 128
    }

    suspend fun index(context: Context): List<IconEntry> {
        index?.let { return it }
        return mutex.withLock {
            index ?: withContext(Dispatchers.IO) {
                val raw = context.assets.open("icons/index.json").use { it.readBytes().decodeToString() }
                json.decodeFromString<List<IconEntry>>(raw).also { index = it }
            }
        }
    }

    suspend fun vector(context: Context, id: String): ImageVector? {
        synchronized(vectors) { vectors[id] }?.let { return it }
        val paths = withContext(Dispatchers.IO) { pathsFor(context, id) } ?: return null
        // Path parsing is cheap but happens 20+ times per screen, so keep it off the main thread.
        return withContext(Dispatchers.Default) { build(id, paths) }?.also { vector ->
            synchronized(vectors) { vectors[id] = vector }
        }
    }

    internal fun rawPathsFor(context: Context, id: String): List<String>? = pathsFor(context, id)

    private fun pathsFor(context: Context, id: String): List<String>? {
        val (set, name) = split(id) ?: return null
        val shard = shardOf(name)
        val key = "$set/$shard"
        val shardMap = synchronized(shards) {
            shards.getOrPut(key) {
                runCatching {
                    val raw = context.assets.open("icons/paths/$set/$shard.json")
                        .use { it.readBytes().decodeToString() }
                    json.decodeFromString<Map<String, List<String>>>(raw)
                }.getOrDefault(emptyMap())
            }
        }
        return shardMap[id]
    }

    fun build(id: String, rawPaths: List<String>): ImageVector? = runCatching {
        val builder = ImageVector.Builder(
            name = id,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        )
        for (raw in rawPaths) {
            if (raw.length < 3) continue
            val filled = raw.startsWith("f:")
            builder.addPath(
                pathData = addPathNodes(raw.substring(2)),
                fill = if (filled) SolidColor(Color.Black) else null,
                stroke = if (filled) null else SolidColor(Color.Black),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
        builder.build()
    }.getOrNull()

    private fun split(id: String): Pair<String, String>? {
        val colon = id.indexOf(':')
        if (colon <= 0 || colon == id.lastIndex) return null
        return id.substring(0, colon) to id.substring(colon + 1)
    }

    fun shardOf(name: String): String {
        val first = name.firstOrNull()?.lowercaseChar() ?: '_'
        return if (first in 'a'..'z' || first in '0'..'9') first.toString() else "_"
    }
}

/** Command icon: library vector when set, otherwise the hand-drawn fallback. */
@Composable
fun CommandGlyph(
    iconId: String?,
    fallback: Ic,
    color: Color,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    if (iconId == null) {
        LineIcon(fallback, color, size, modifier = modifier)
        return
    }
    val context = LocalContext.current.applicationContext
    val vector by produceState<ImageVector?>(null, iconId, context) {
        value = IconCatalog.vector(context, iconId)
    }
    val image = vector
    if (image == null) {
        LineIcon(fallback, color, size, modifier = modifier)
    } else {
        Image(
            painter = rememberVectorPainter(image),
            contentDescription = null,
            modifier = modifier.size(size),
            contentScale = ContentScale.Fit,
            colorFilter = ColorFilter.tint(color),
        )
    }
}
