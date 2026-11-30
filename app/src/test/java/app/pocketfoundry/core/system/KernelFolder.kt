package app.pocketfoundry.core.system

import java.io.File

internal fun kernelFolder(parent: File, name: String, vararg files: Pair<String, Any?>): File =
    File(parent, name).apply {
        mkdirs()
        for ((file, text) in files) if (text != null) File(this, file).writeText("$text\n")
    }
