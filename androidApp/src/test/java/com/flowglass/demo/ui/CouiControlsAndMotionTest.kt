package com.flowglass.demo.ui

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

/** Pure-JVM gates for COUI physics, palettes and motion tokens (no Robolectric). */
class CouiControlsAndMotionTest {
    private fun channel(v: Float): Double {
        val c = v.toDouble()
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(color: Color): Double =
        0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)

    private fun contrast(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    @Test
    fun springOverScrollerFollowsColorOsRk4Physics() {
        val scroller = CouiSpringOverScroller()
        val viewport = 1000f

        val first = scroller.applyDragDelta(0f, 100f, viewport)
        val secondDelta = scroller.applyDragDelta(first, 100f, viewport) - first
        assertTrue("拖拽阻尼必须随位移递增而变硬", first > secondDelta && secondDelta > 0f)

        val maxOver = viewport * CouiMotionTokens.OverscrollFlingSaturation
        assertEquals("过冲必须收敛到屏幕高度的 37.31%", maxOver, scroller.absorbFlingVelocity(1_000_000f, viewport), 0.01f)
        val reverse = scroller.absorbFlingVelocity(-4000f, viewport)
        assertTrue("反向 fling 必须保持符号且不超过饱和值", reverse < 0f && abs(reverse) <= maxOver)

        scroller.offset = 240f
        scroller.velocity = 0f
        var frames = 0
        while (scroller.isActive() && frames < 600) {
            scroller.step(1f / 60f)
            frames++
        }
        assertFalse("RK4 弹簧必须在 10 秒内收敛", scroller.isActive())
        assertTrue("平衡点必须回到 0", abs(scroller.offset) < 1f)
        assertTrue("收敛帧数应满足弹簧响应", frames < 240)
    }

    @Test
    fun couiPalettesPassReadableContrast() {
        for (dark in listOf(false, true)) {
            val p = UiStyle.COUI.palette(dark)
            assertTrue("${p.name}: 正文/卡片 ≥ 7", contrast(p.onSurface, p.card) >= 7.0)
            assertTrue("${p.name}: 次要/卡片 ≥ 4.5", contrast(p.onSurfaceVar, p.card) >= 4.5)
            assertTrue("${p.name}: 弱化/卡片 ≥ 4.5", contrast(p.muted, p.card) >= 4.5)
            assertTrue("${p.name}: 弱化/内嵌 ≥ 4.5", contrast(p.muted, p.tonal) >= 4.5)
            assertTrue("${p.name}: 主色/浅底 ≥ 4.5", contrast(p.primary, p.primarySoft) >= 4.5)
            assertTrue("${p.name}: 按钮字/主色 ≥ 4.5", contrast(p.onPrimary, p.primary) >= 4.5)
            assertEquals("${p.name}: 底栏焦散阴影必须为 45/255 alpha", 45f / 255f, p.navShadow.alpha, 0.002f)
        }
    }

    @Test
    fun couiMotionTokensStayValid() {
        val switchSpring = CouiMotionTokens.switchSpring<Float>()
        assertTrue("弹簧阻尼比必须在 0..1", switchSpring.dampingRatio in 0.05f..1f)
        assertTrue("弹簧刚度必须为正", switchSpring.stiffness > 0f)
        assertEquals(1.30f, CouiMotionTokens.SwitchStretchPeak, 0.0001f)
        assertTrue("低动效门控依赖系统缩放", CouiMotionTokens.BarHideMs in 1..1000)
        assertTrue("模糊半径应保持 25px", CouiChromeTokens.BarBlurRadiusPx == 25f)
        assertTrue("返回键模糊半径应保持 4px", CouiChromeTokens.BackBlurRadiusPx == 4f)
        assertTrue("亮/暗细边必须不同", CouiChromeTokens.hairline(false) != CouiChromeTokens.hairline(true))
        assertTrue("菜单按压高亮必须区分亮/暗", CouiChromeTokens.menuPress(false) != CouiChromeTokens.menuPress(true))
    }
}
