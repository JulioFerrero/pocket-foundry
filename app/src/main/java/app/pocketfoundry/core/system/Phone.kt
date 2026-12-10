package app.pocketfoundry.core.system

import android.app.ActivityManager
import android.content.Context

/** What the phone has, read when the app first opens to pick its settings: from then on they are the player's. */
class Phone(val ramBytes: Long, val lowRam: Boolean, val cores: Int) {
    val small get() = lowRam || ramBytes < SMALL

    /** Android gives a 12 GB phone's memory as 11.2 GB or so: what the kernel keeps isn't in it. */
    val ramGb get() = SIZES_GB.firstOrNull { (it.toLong() shl 30) >= ramBytes } ?: ((ramBytes shr 30) + 1).toInt()

    fun summary(gpu: String?) = listOfNotNull("$ramGb GB RAM", "$cores cores", gpu).joinToString(" · ")

    companion object {
        private const val SMALL = 3L shl 30
        private val SIZES_GB = listOf(1, 2, 3, 4, 6, 8, 12, 16, 18, 24, 32)

        fun of(context: Context): Phone {
            val am = context.applicationContext.getSystemService(ActivityManager::class.java)
            val info = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
            return Phone(info.totalMem, am.isLowRamDevice, java.lang.Runtime.getRuntime().availableProcessors())
        }

        fun setDefaultsOnce(context: Context) = setDefaultsOnce(Settings(context), of(context))

        internal fun setDefaultsOnce(settings: Settings, phone: Phone) {
            // 0.9.7-beta.11 put the sounds on storage on every phone, 360 MB written at each start.
            if (settings.phoneDefaultsSet && !settings.soundsByRam && !phone.small) settings.soundsOnStorage = false
            settings.soundsByRam = true
            if (settings.phoneDefaultsSet) return
            settings.setPhoneDefaults(phone, onlyUnset = true)
            settings.phoneDefaultsSet = true
        }
    }
}
