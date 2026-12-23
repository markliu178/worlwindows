package worlwindow.app.ui.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageResourceNamesTest {

    @Test
    fun `简体图片名按命中概率生成主候选`() {
        val rounds = imageCandidateRounds("simplified/fullsize_vehicles_cars_simplified.png")

        assertEquals(
            listOf(
                "simplified/fullsize_vehicles_cars_simplified.png",
                "fullsize_vehicles_cars.png",
                "simplified/fullsize_vehicles_cars.png",
                "fullsize_vehicles_cars_simplified.png",
            ),
            rounds.first(),
        )
        // 第二轮是扩展名变体：同名词换了常见图片后缀。
        assertTrue(rounds[1].contains("fullsize_vehicles_cars.jpg"))
        assertTrue(rounds[1].contains("fullsize_vehicles_cars.webp"))
        assertFalse(rounds[1].contains("fullsize_vehicles_cars.png"))
    }

    @Test
    fun `没有简体后缀时仍保留原样候选`() {
        assertEquals(
            listOf("thumb_vehicles_cars.png"),
            imagePrimaryNames("thumb_vehicles_cars.png"),
        )
    }

    @Test
    fun `后缀兜底先原图名再翻译版名`() {
        assertEquals(
            listOf("thumb_vehicles_cars.png", "thumb_vehicles_cars_simplified.png"),
            imageSuffixes("simplified/thumb_vehicles_cars_simplified.png"),
        )
    }

    @Test
    fun `图片扩展名识别`() {
        assertTrue(isImageResourceName("a/b.PNG"))
        assertTrue(isImageResourceName("a.webp"))
        assertFalse(isImageResourceName("oaldpex.js"))
        assertFalse(isImageResourceName("noext"))
    }
}
