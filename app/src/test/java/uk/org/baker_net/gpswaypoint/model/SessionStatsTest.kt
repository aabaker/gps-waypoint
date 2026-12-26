package uk.org.baker_net.gpswaypoint.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionStatsTest {

    @Test
    fun `empty session has no values`() {
        val s = SessionStats()
        assertNull(s.averageSpeedMps(1_000))
        assertNull(s.averageHeartRate)
        assertNull(s.peakHeartRate)
    }

    @Test
    fun `average speed includes time stopped and freezes on finish`() {
        val s = SessionStats()
        s.addFix(0f, 1_000)
        s.addFix(100f, 11_000)
        assertEquals(5f, s.averageSpeedMps(21_000)!!, 0.001f)
        s.finish(21_000)
        assertEquals(5f, s.averageSpeedMps(99_000)!!, 0.001f)
    }

    @Test
    fun `heart rate average and peak ignore zero readings`() {
        val s = SessionStats()
        listOf(100, 0, 150, 110).forEach(s::addHeartRate)
        assertEquals(120, s.averageHeartRate)
        assertEquals(150, s.peakHeartRate)
        s.reset()
        assertNull(s.peakHeartRate)
    }
}
