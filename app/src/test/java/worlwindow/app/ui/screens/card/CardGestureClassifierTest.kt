package worlwindow.app.ui.screens.card

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 卡片手势分类规则（第 7 层，验收 十六.11 手势部分）。
 *
 * 区间按分层清单 8.9 以单一角度推导：右 |θ|≤A、左 |θ−180°|≤A、
 * 上 |θ−90°|≤A、下 |θ+90°|≤A。
 */
class CardGestureClassifierTest {

    private val minDistance = 10f

    @Test
    fun `右滑区间按角度触发`() {
        assertEquals(SwipeDirection.RIGHT, classify(100f, 0f))
        assertEquals(SwipeDirection.RIGHT, classify(100f, -100f * kotlin.math.tan(Math.toRadians(30.0)).toFloat()))
        assertNull(classify(100f, -100f)) // -45° 超出 ±36°
    }

    @Test
    fun `左滑区间按角度触发`() {
        assertEquals(SwipeDirection.LEFT, classify(-100f, 0f))
        assertEquals(SwipeDirection.LEFT, classify(-100f, -100f * kotlin.math.tan(Math.toRadians(30.0)).toFloat()))
        assertNull(classify(-100f, -100f))
    }

    @Test
    fun `上滑区间按角度触发`() {
        assertEquals(SwipeDirection.UP, classify(0f, -100f))
        assertEquals(
            SwipeDirection.UP,
            classify(100f * kotlin.math.tan(Math.toRadians(30.0)).toFloat(), -100f),
        )
        assertNull(classify(-100f, -100f))
    }

    @Test
    fun `下滑区间按角度触发`() {
        assertEquals(SwipeDirection.DOWN, classify(0f, 100f))
        assertEquals(
            SwipeDirection.DOWN,
            classify(100f * kotlin.math.tan(Math.toRadians(30.0)).toFloat(), 100f),
        )
        assertNull(classify(100f, 100f))
    }

    @Test
    fun `距离不足不触发`() {
        assertNull(CardGestureClassifier.classify(Offset(3f, 0f), 36, minDistance))
    }

    @Test
    fun `位移不足但速度足够时按速度方向触发`() {
        assertEquals(
            SwipeDirection.RIGHT,
            CardGestureClassifier.classify(
                totalDrag = Offset(3f, 0f),
                angleDegrees = 36,
                minDistancePx = minDistance,
                velocity = Offset(1200f, 0f),
                minVelocityPxPerSec = 900f,
            ),
        )
        assertNull(
            CardGestureClassifier.classify(
                totalDrag = Offset(3f, 0f),
                angleDegrees = 36,
                minDistancePx = minDistance,
                velocity = Offset(500f, 0f),
                minVelocityPxPerSec = 900f,
            ),
        )
    }

    @Test
    fun `角度被限制在合法范围`() {
        // 角度 5° 被提升到 10°：15° 拖角不再落入任何区间
        assertNull(CardGestureClassifier.classify(Offset(100f, -27f), 5, minDistance))
    }

    private fun classify(dx: Float, dy: Float): SwipeDirection? =
        CardGestureClassifier.classify(Offset(dx, dy), 36, minDistance)
}
