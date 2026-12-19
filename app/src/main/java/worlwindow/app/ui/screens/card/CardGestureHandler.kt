package worlwindow.app.ui.screens.card

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * 卡片滑动手势方向（需求 七 手势 1–4）。
 */
enum class SwipeDirection {
    /** 右滑：标记“认识”。 */
    RIGHT,

    /** 左滑：撤回上一个单词。 */
    LEFT,

    /** 上滑：标记“很熟悉”。 */
    UP,

    /** 下滑：进入单词详情页。 */
    DOWN,
}

/**
 * 卡片滑动手势分类（第 7 层，纯 JVM 可单测）。
 *
 * 按设置角度推导四个方向区间（分层清单 8.9）：
 * - 右滑：|θ| ≤ A；
 * - 左滑：|θ − 180°| ≤ A；
 * - 上滑：|θ − 90°| ≤ A；
 * - 下滑：|θ + 90°| ≤ A。
 *
 * θ 为拖动向量的数学角（y 轴向上、单位为度）。拖动距离不足 [minDistancePx]
 * 或落在方向盲区时返回 null（视为普通拖动，卡片回弹）。
 */
object CardGestureClassifier {

    /**
     * 判定一次拖拽的方向；无效拖拽返回 null。
     *
     * 位移不足 [minDistancePx] 时，若松手速度达到 [minVelocityPxPerSec]，
     * 按速度方向判定——短促快滑（flick）也应立即生效，而不是回弹后再滑一次。
     */
    fun classify(
        totalDrag: Offset,
        angleDegrees: Int,
        minDistancePx: Float,
        velocity: Offset = Offset.Zero,
        minVelocityPxPerSec: Float = 0f,
    ): SwipeDirection? {
        val dragDistance = distance(totalDrag)
        val speed = distance(velocity)
        val vector = when {
            dragDistance >= minDistancePx -> totalDrag
            speed >= minVelocityPxPerSec && speed > 0f -> velocity
            else -> return null
        }
        val theta = normalize(
            Math.toDegrees(atan2(-vector.y.toDouble(), vector.x.toDouble())),
        )
        val angle = angleDegrees.toDouble().coerceIn(
            MIN_ANGLE_DEGREES.toDouble(),
            MAX_ANGLE_DEGREES.toDouble(),
        )
        return when {
            abs(theta) <= angle -> SwipeDirection.RIGHT
            abs(normalize(theta - 180.0)) <= angle -> SwipeDirection.LEFT
            abs(theta - 90.0) <= angle -> SwipeDirection.UP
            abs(theta + 90.0) <= angle -> SwipeDirection.DOWN
            else -> null
        }
    }

    const val MIN_ANGLE_DEGREES: Int = 10
    const val MAX_ANGLE_DEGREES: Int = 80

    private fun distance(offset: Offset): Float =
        sqrt(offset.x * offset.x + offset.y * offset.y)

    /** 归一化角度到 (-180, 180]。 */
    private fun normalize(degrees: Double): Double {
        var value = degrees % 360.0
        if (value > 180.0) value -= 360.0
        if (value <= -180.0) value += 360.0
        return value
    }
}
