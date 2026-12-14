package app.pocketfoundry.ui.controller

/**
 * Factorio also puts the focus in a text box by itself, as in its login box at the start: the phone's keyboard comes
 * only for a box the player opened or tapped just before.
 */
class TypingIntent(private val windowMs: Long) {
    private var inputAt: Long? = null

    fun input(now: Long) {
        inputAt = now
    }

    fun asked(now: Long) = inputAt?.let { now - it <= windowMs } ?: false
}
