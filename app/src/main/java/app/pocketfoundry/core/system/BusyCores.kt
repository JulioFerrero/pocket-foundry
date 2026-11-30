package app.pocketfoundry.core.system

object BusyCores {
    init {
        System.loadLibrary("pocketfoundry")
    }

    @JvmStatic external fun start(cores: IntArray): Long
    @JvmStatic external fun stop(handle: Long)
}
