package worlwindow.app.domain.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditDistanceTest {

    @Test
    fun `长度阈值符合需求`() {
        assertEquals(0, EditDistance.allowedDistanceByLength(7))
        assertEquals(2, EditDistance.allowedDistanceByLength(8))
        assertEquals(2, EditDistance.allowedDistanceByLength(14))
        assertEquals(1, EditDistance.allowedDistanceByLength(15))
        assertEquals(1, EditDistance.allowedDistanceByLength(30))
    }

    @Test
    fun `相同单词距离为 0`() {
        assertEquals(0, EditDistance.distanceWithin("receive", "receive", 2))
    }

    @Test
    fun `八到十四长度允许两处差异`() {
        assertEquals(2, EditDistance.distanceWithin("recieve", "receive", 2))
        assertEquals(1, EditDistance.distanceWithin("beautifull", "beautiful", 2))
        assertNull(EditDistance.distanceWithin("abcdefgh", "abcdefxy", 1))
    }

    @Test
    fun `长度不小于十五时只允许一处差异`() {
        assertEquals(1, EditDistance.distanceWithin("international", "internationai", 1))
        assertNull(EditDistance.distanceWithin("international", "internatiomai", 1))
    }

    @Test
    fun `长度差超过上限直接返回空`() {
        assertNull(EditDistance.distanceWithin("short", "considerablylonger", 2))
    }

    @Test
    fun `小于八不启用模糊匹配`() {
        assertEquals(0, EditDistance.allowedDistanceByLength(5))
        assertNull(EditDistance.distanceWithin("apple", "appla", 0))
    }
}
