package app.pocketfoundry.core.drivers

import android.content.Context
import app.pocketfoundry.core.drivers.Drivers.CPU
import app.pocketfoundry.core.drivers.Drivers.Outcome
import app.pocketfoundry.core.drivers.Drivers.PHONE
import app.pocketfoundry.core.system.Paths

internal object Recommender {
    class Pick(val id: String, val ahead: List<String>)

    private class Past(private val context: Context) {
        fun failedInGame(id: String) = DriverRecords.outcome(context, id) == Outcome.FAILED
        fun didntStart(id: String) = DriverRecords.outcome(context, id) == Outcome.DIDNT_START
        fun failedCheck(id: String) = DriverCheck.kept(context, id)?.passed == false
        fun passedOver(id: String) = didntStart(id) || failedCheck(id)
        fun cantPlay(id: String) = passedOver(id) || failedInGame(id)
    }

    private class Recommendation(val pick: Pick, val mobileGlues: String?, val rival: String?,
                                 val glesFaster: Boolean, val past: Past)

    fun recommended(context: Context): String = recommendation(context).pick.id

    private fun recommendation(context: Context): Recommendation {
        val (fitting, gles) = line(context)
        val vulkan = Gpu.hasVulkan(context)
        val past = Past(context)
        val rival = rival(fitting, vulkan, gles, isMali(), past::cantPlay)
        val glesFaster = rival != null && gles.firstOrNull()
            ?.let { faster(speed(context, it), speed(context, rival)) } == true
        return Recommendation(pick(fitting, vulkan, gles, glesFaster, past::failedInGame, past::passedOver),
                              gles.firstOrNull(), rival, glesFaster, past)
    }

    /** By a game's end, one that failed has moved the app's pick on. */
    fun why(context: Context): Drivers.Why {
        if (Drivers.playerChoice(context) != null) return Drivers.Why(true, "")
        val made = recommendation(context)
        val name = { id: String -> Drivers.name(context, id) }
        val passedBy = made.pick.ahead.mapNotNull { id ->
            when {
                made.past.failedInGame(id) -> "${name(id)} failed in a game"
                made.past.didntStart(id) -> "${name(id)} didn't start"
                made.past.failedCheck(id) -> "${name(id)}'s check: ${DriverCheck.kept(context, id)?.brief}"
                else -> null
            }
        }
        val reasons = listOfNotNull(speedTestWords(context, made)) + passedBy
        return Drivers.Why(false, reasons.ifEmpty { listOf("first in line for this GPU") }.joinToString("; "))
    }

    private fun speedTestWords(context: Context, made: Recommendation): String? {
        val rival = made.rival ?: return null
        val mobileGlues = made.mobileGlues ?: return null
        if (made.pick.id !in listOf(rival, mobileGlues) || !timed(context, rival) || !timed(context, mobileGlues)) {
            return null
        }
        val gles = Drivers.name(context, mobileGlues)
        val other = Drivers.name(context, rival)
        return if (made.glesFaster) "the speed test drew $gles faster than $other"
               else "the speed test drew $other at least as fast as $gles"
    }

    fun toTime(context: Context): String? {
        if (Drivers.playerChoice(context) != null) return null
        val made = recommendation(context)
        val rival = made.rival ?: return null
        val mobileGlues = made.mobileGlues ?: return null
        val both = listOf(rival, mobileGlues)
        if (made.pick.id !in both || both.any(made.past::cantPlay)) return null
        return both.firstOrNull { !timed(context, it) }
    }

    private fun speed(context: Context, id: String) = DriverCheck.kept(context, id)?.speed.orEmpty()

    private fun timed(context: Context, id: String) = DriverCheck.kept(context, id)?.speed != null

    private fun isMali() = Gpu.name?.contains("Mali", ignoreCase = true) == true

    /**
     * A Redmi Note 10S's 4-core G76 played at 54-60 FPS on MobileGlues and 25-40 on the PanVK listed first for the G76,
     * which a Huawei P30's 10-core G76 plays at 60 (#85). Where the catalog lists MobileGlues for a GPU, its players'
     * games decided; Turnip and RADV play better than the phone's OpenGL ES.
     */
    internal fun rival(fitting: List<String>, vulkan: Boolean, gles: List<String>, mali: Boolean,
                       out: (String) -> Boolean): String? {
        val mobileGlues = gles.firstOrNull() ?: return null
        if (mobileGlues in fitting) return null
        val first = (fitting + listOfNotNull(PHONE.takeIf { vulkan })).firstOrNull { it !in gles && !out(it) }
        return first?.takeIf { it == PHONE || mali }
    }

    private fun line(context: Context): Pair<List<String>, List<String>> {
        val online = Drivers.downloads(context)
        val paths = Paths(context)
        val listed = Drivers.listed(context)
            .filter { !it.testing && (online || DriverImport.downloaded(paths, it.id) != null ||
                                      DriverImport.bundled(context).any { bundled -> bundled.id == it.id }) }
            .sortedBy { it.priority }
        return listed.filter { Catalog.fits(it, Gpu.name, Catalog.android) }.map { it.id } to
            listed.filter { it.kind == Catalog.Kind.GLES }.map { it.id }
    }

    /** MobileGlues is timed through SDL, which drew the phone's Vulkan at half its GLX speed on a Xiaomi 12T. */
    internal fun faster(a: List<SpeedTest.Measured>, b: List<SpeedTest.Measured>): Boolean {
        val fine = a.maxByOrNull { it.pixels } ?: return false
        val other = b.firstOrNull { it.pixels == fine.pixels } ?: return false
        return fine.ms < other.ms
    }

    internal fun pick(fitting: List<String>, vulkan: Boolean, gles: List<String>, glesFaster: Boolean = false,
                      failedInGame: (String) -> Boolean = { false }, passedOver: (String) -> Boolean): Pick {
        val phone = listOfNotNull(PHONE.takeIf { vulkan })
        val line = (if (glesFaster) gles + fitting + phone else fitting + phone + gles).distinct()
        // Drivers not in gles go through the same Mesa and Vulkan and likely fail the same way (#76: PanVK lost the
        // GPU, the phone's driver drew black textures, MobileGlues played).
        val usable = if (line.any { it !in gles && failedInGame(it) }) gles else line
        val id = usable.firstOrNull { !passedOver(it) && !failedInGame(it) } ?: CPU
        return Pick(id, line.takeWhile { it != id })
    }
}
