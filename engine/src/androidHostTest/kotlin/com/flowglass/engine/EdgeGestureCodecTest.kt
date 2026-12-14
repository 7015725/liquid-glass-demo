package com.flowglass.engine

import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EdgeGestureCodecTest {
    private val meta = requireNotNull(BuiltInComponents.registry().find("trigger.edge_gesture"))

    @Test
    fun formatsSegmentByEdgeAxisUsingTopMiddleBottomAndLeftMiddleRight() {
        val rightEnd = ParameterCodec.formatComponent(
            meta,
            mapOf(
                "edge" to JsonPrimitive("right"),
                "segment" to JsonPrimitive("end"),
                "direction" to JsonPrimitive("left"),
                "minDistance" to JsonPrimitive(8),
                "intercept" to JsonPrimitive("off"),
            ),
        )
        assertEquals("右侧|下|向左|8%|关闭", rightEnd)

        val leftStart = ParameterCodec.formatComponent(
            meta,
            mapOf(
                "edge" to JsonPrimitive("left"),
                "segment" to JsonPrimitive("start"),
                "direction" to JsonPrimitive("right"),
                "minDistance" to JsonPrimitive(8),
                "intercept" to JsonPrimitive("off"),
            ),
        )
        assertEquals("左侧|上|向右|8%|关闭", leftStart)

        val topStart = ParameterCodec.formatComponent(
            meta,
            mapOf(
                "edge" to JsonPrimitive("top"),
                "segment" to JsonPrimitive("start"),
                "direction" to JsonPrimitive("down"),
                "minDistance" to JsonPrimitive(8),
                "intercept" to JsonPrimitive("off"),
            ),
        )
        assertEquals("顶部|左|向下|8%|关闭", topStart)

        val bottomEnd = ParameterCodec.formatComponent(
            meta,
            mapOf(
                "edge" to JsonPrimitive("bottom"),
                "segment" to JsonPrimitive("end"),
                "direction" to JsonPrimitive("up"),
                "minDistance" to JsonPrimitive(8),
                "intercept" to JsonPrimitive("off"),
            ),
        )
        assertEquals("底部|右|向上|8%|关闭", bottomEnd)

        val anyStart = ParameterCodec.formatComponent(
            meta,
            mapOf(
                "edge" to JsonPrimitive("any"),
                "segment" to JsonPrimitive("start"),
                "direction" to JsonPrimitive("any"),
                "minDistance" to JsonPrimitive(8),
                "intercept" to JsonPrimitive("off"),
            ),
        )
        assertEquals("任意边缘|上/左|任意方向|8%|关闭", anyStart)
    }

    @Test
    fun parsesLegacyStartEndLabelsAndNewDirectionalLabelsLosslessly() {
        val cases = listOf(
            "右侧|起始段|向左|8%|关闭" to "start",
            "右侧|中段|向左|8%|关闭" to "middle",
            "右侧|末端段|向左|8%|关闭" to "end",
            "右侧|上|向左|8%|关闭" to "start",
            "右侧|中|向左|8%|关闭" to "middle",
            "右侧|下|向左|8%|关闭" to "end",
            "顶部|左|向下|8%|关闭" to "start",
            "顶部|中|向下|8%|关闭" to "middle",
            "顶部|右|向下|8%|关闭" to "end",
            "任意边缘|上/左|任意方向|8%|关闭" to "start",
            "任意边缘|下/右|任意方向|8%|关闭" to "end",
        )
        for ((text, expectedSegment) in cases) {
            val parsed = ParameterCodec.parseComponent(meta, text)
            assertEquals(JsonPrimitive(expectedSegment), parsed["segment"], "Failed for $text")
        }
    }

    @Test
    fun descriptionExplainsTopMiddleBottomAndLeftMiddleRightSplit() {
        assertTrue("上/中/下" in meta.description, "Expected 上/中/下 in ${meta.description}")
        assertTrue("左/中/右" in meta.description, "Expected 左/中/右 in ${meta.description}")
    }
}
