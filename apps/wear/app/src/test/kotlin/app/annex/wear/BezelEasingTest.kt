package app.annex.wear

import org.junit.Assert.*
import org.junit.Test

class BezelEasingTest {
    @Test fun largeClickStartsGentlyAndSettles() {
        val motion = BezelEasing()
        motion.turn(100f)
        var total = motion.advance(16f)
        assertTrue(total in 0f..5.4f)
        repeat(20) {
            val step = motion.advance(16f)
            assertTrue(step in 0f..6.652f)
            total += step
        }
        assertFalse(motion.moving)
        assertEquals(62.72857f, total, 0.001f)
    }

    @Test fun sevenClicksCoverThePreviousTenInBothDirections() {
        for (delta in listOf(20f, -20f, 48f, -48f)) {
            val motion = BezelEasing()
            var distance = 0f
            repeat(7) {
                motion.turn(delta)
                repeat(12) { distance += motion.advance(16f) }
            }
            repeat(20) { distance += motion.advance(16f) }
            val previous = (delta * 0.941f).coerceIn(-43.91f, 43.91f)
            assertEquals(10 * previous, distance, 0.1f)
        }
    }

    @Test fun rapidTurnsAndFrameStallsStayBounded() {
        val motion = BezelEasing()
        repeat(40) {
            motion.turn(48f)
            assertTrue(motion.advance(16f) in 0f..6.652f)
        }
        assertTrue(motion.advance(150f) in 0f..9.147f)
        motion.turn(-48f)
        assertTrue(motion.advance(16f) < 0f)
        motion.stop()
        assertEquals(0f, motion.advance(16f), 0f)
    }
}
