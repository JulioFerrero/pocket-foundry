package app.pocketfoundry.core.system

import app.pocketfoundry.core.drivers.GraphicsDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneTest {
    private val small = Phone(ramBytes = 2_800_000_000, lowRam = false, cores = 8)
    private val big = Phone(ramBytes = 11_600_000_000, lowRam = false, cores = 8)

    @Test fun `a phone's memory shows as the size it was sold with`() {
        assertEquals(3, small.ramGb)
        assertEquals(12, big.ramGb)
        assertEquals("12 GB RAM · 8 cores · Adreno (TM) 830", big.summary("Adreno (TM) 830"))
        assertEquals("3 GB RAM · 8 cores", small.summary(null))
    }

    @Test fun `under 3 GB, or Android's low-RAM phones, is small`() {
        assertTrue(small.small)
        assertFalse(big.small)
        assertTrue(Phone(ramBytes = 8L shl 30, lowRam = true, cores = 4).small)
    }

    @Test fun `a small phone starts with the settings that take less memory`() {
        val settings = Settings(FakePrefs())
        settings.setPhoneDefaults(small, onlyUnset = true)
        assertTrue(settings.soundsOnStorage)
        assertTrue(settings.lightLoading)
        assertTrue(settings.smoothScaling)
        assertFalse(settings.animatedButtons)
    }

    @Test fun `a bigger phone keeps its sounds in memory and the rest as it was`() {
        val settings = Settings(FakePrefs())
        settings.setPhoneDefaults(big, onlyUnset = true)
        assertFalse(settings.soundsOnStorage)
        assertFalse(settings.lightLoading)
        assertFalse(settings.smoothScaling)
        assertTrue(settings.animatedButtons)
    }

    @Test fun `the player's own choices stay, until Recommended`() {
        val settings = Settings(FakePrefs("soundsOnStorage" to false, "animatedButtons" to true))
        settings.setPhoneDefaults(small, onlyUnset = true)
        assertFalse(settings.soundsOnStorage)
        assertTrue(settings.animatedButtons)
        assertTrue(settings.lightLoading)
        settings.setPhoneDefaults(small, onlyUnset = false)
        assertTrue(settings.soundsOnStorage)
        assertFalse(settings.animatedButtons)
    }

    @Test fun `a bigger phone that 0_9_7-beta_11 gave sounds on storage gets them back in memory, once`() {
        val upgraded = Settings(FakePrefs("phoneDefaultsSet" to true, "soundsOnStorage" to true))
        Phone.setDefaultsOnce(upgraded, big)
        assertFalse(upgraded.soundsOnStorage)
        upgraded.soundsOnStorage = true
        Phone.setDefaultsOnce(upgraded, big)
        assertTrue(upgraded.soundsOnStorage)

        val smallUpgraded = Settings(FakePrefs("phoneDefaultsSet" to true, "soundsOnStorage" to true))
        Phone.setDefaultsOnce(smallUpgraded, small)
        assertTrue(smallUpgraded.soundsOnStorage)

        val fresh = Settings(FakePrefs())
        Phone.setDefaultsOnce(fresh, big)
        assertFalse(fresh.soundsOnStorage)
        assertTrue(fresh.phoneDefaultsSet)
    }

    @Test fun `a small phone's game starts at half resolution or coarser`() {
        assertEquals(200, GraphicsDefaults.resolution(150, small = true))
        assertEquals(300, GraphicsDefaults.resolution(300, small = true))
        assertEquals(150, GraphicsDefaults.resolution(150, small = false))
    }
}
