package app.pocketfoundry.core.logs

import app.pocketfoundry.core.game.FrameCounter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameRateSamplerTest {
    private fun sample(frames: Long, seconds: Double) = FrameCounter.Sample(frames, (seconds * 1e9).toLong())

    @Test fun `the rate is the frames drawn between two looks over the time between their swaps`() {
        assertEquals(60f, FrameRateSampler.rate(sample(1000, 10.0), sample(1300, 15.0))!!, 0.001f)
    }

    @Test fun `no rate without a look before, or with nothing drawn since`() {
        assertNull(FrameRateSampler.rate(null, sample(1000, 10.0)))
        assertNull(FrameRateSampler.rate(sample(1000, 10.0), sample(1000, 15.0)))
        assertNull(FrameRateSampler.rate(sample(1000, 10.0), sample(1300, 10.0)))
    }
}
