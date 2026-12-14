package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class RecordingLimitTest {
    @Test
    fun theBufferDoublesUpToThirtyMinutes() {
        val max = 16_000 * 60 * MAX_RECORDING_MINUTES
        var size = 16_000 * 60
        val sizes = mutableListOf(size)
        while (size < max) { size = grownCapacity(size, max); sizes += size }
        assertEquals(listOf(1, 2, 4, 8, 16, 30).map { it * 16_000 * 60 }, sizes)
        assertEquals(max, grownCapacity(max, max))
    }
}
