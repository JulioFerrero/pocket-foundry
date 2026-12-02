package app.pocketfoundry.core.saves

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.util.Log
import android.webkit.MimeTypeMap
import app.pocketfoundry.core.system.Paths
import app.pocketfoundry.core.system.TAG
import app.pocketfoundry.R
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

class GameFilesProvider : DocumentsProvider() {
    /** Files can't open a root that isn't a folder. */
    private val base by lazy { Paths(context!!).gameData.apply { mkdirs() }.canonicalFile }

    override fun onCreate() = true

    override fun queryRoots(projection: Array<String>?): Cursor = MatrixCursor(projection ?: ROOT_COLUMNS).apply {
        newRow()
            .add(Root.COLUMN_ROOT_ID, ROOT)
            .add(Root.COLUMN_DOCUMENT_ID, "/")
            .add(Root.COLUMN_TITLE, context!!.getString(R.string.app_name))
            .add(Root.COLUMN_SUMMARY, "Factorio's mods, saves and config")
            .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_SUPPORTS_IS_CHILD)
            .add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
            .add(Root.COLUMN_AVAILABLE_BYTES, base.freeSpace)
            .add(Root.COLUMN_MIME_TYPES, "*/*")
    }

    override fun queryDocument(documentId: String, projection: Array<String>?): Cursor =
        MatrixCursor(projection ?: DOCUMENT_COLUMNS).apply { add(file(documentId)) }

    override fun queryChildDocuments(parentId: String, projection: Array<String>?, sortOrder: String?): Cursor =
        MatrixCursor(projection ?: DOCUMENT_COLUMNS).apply {
            file(parentId).listFiles()?.filterNot { hidden(base, it) }?.forEach { add(it) }
            setNotificationUri(context!!.contentResolver, DocumentsContract.buildChildDocumentsUri(authority(context!!), parentId))
        }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor =
        ParcelFileDescriptor.open(file(documentId), ParcelFileDescriptor.parseMode(mode))

    override fun isChildDocument(parentId: String, documentId: String) =
        file(documentId).path.startsWith(file(parentId).path + "/")

    override fun createDocument(parentId: String, mimeType: String, displayName: String): String {
        val parent = file(parentId)
        if (!isPlainName(displayName)) throw IOException("Couldn't create $displayName")
        if (displayName.startsWith(".")) throw IOException("Names starting with a dot stay hidden")
        val isDir = mimeType == Document.MIME_TYPE_DIR
        var file = File(parent, displayName)
        if (!isDir && replacesMod(base, file) && !file.delete()) throw IOException("Couldn't replace $displayName")
        var n = 1
        while (file.exists() || hidden(base, file)) file = File(parent, numberedName(displayName, n++, isDir))
        val made = if (isDir) file.mkdir() else file.createNewFile()
        if (!made) throw IOException("Couldn't create $displayName")
        changed(parent)
        return id(file)
    }

    override fun deleteDocument(documentId: String) {
        val file = file(documentId)
        if (file == base || !file.deleteRecursively()) throw IOException("Couldn't delete ${file.name}")
        changed(file.parentFile!!)
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        val file = file(documentId)
        val renamed = File(file.parentFile, displayName)
        if (file == base || !isPlainName(displayName) || renamed.exists() || hidden(base, renamed) ||
            !file.renameTo(renamed)) {
            throw IOException("Couldn't rename ${file.name}")
        }
        changed(file.parentFile!!)
        return id(renamed)
    }

    private fun MatrixCursor.add(file: File) {
        var flags = if (file.isDirectory) Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE
        if (file != base) flags = flags or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        newRow()
            .add(Document.COLUMN_DOCUMENT_ID, id(file))
            .add(Document.COLUMN_DISPLAY_NAME, if (file == base) context!!.getString(R.string.app_name) else file.name)
            .add(Document.COLUMN_MIME_TYPE, mime(file))
            .add(Document.COLUMN_SIZE, if (file.isDirectory) null else file.length())
            .add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
            .add(Document.COLUMN_FLAGS, flags)
    }

    private fun file(documentId: String) = file(base, documentId)

    private fun id(file: File) = "/" + file.relativeTo(base).path

    private fun mime(file: File): String {
        if (file.isDirectory) return Document.MIME_TYPE_DIR
        val extension = file.extension.lowercase()
        if (extension in TEXT) return "text/plain"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
    }

    private fun changed(dir: File) =
        context!!.contentResolver.notifyChange(DocumentsContract.buildChildDocumentsUri(authority(context!!), id(dir)), null)

    companion object {
        private fun authority(context: Context) = "${context.packageName}.files"
        private const val ROOT = "factorio"

        fun open(activity: Activity) {
            val root = DocumentsContract.buildRootUri(authority(activity), ROOT)
            runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(root, Root.MIME_TYPE_ITEM)) }
                .recoverCatching {
                    activity.startActivity(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
                        .putExtra(DocumentsContract.EXTRA_INITIAL_URI, root))
                }
                .onFailure { Log.w(TAG, "No Files app for the game's folder", it) }
        }

        /** A document id comes from the app asking, which may be any app. */
        internal fun file(base: File, documentId: String): File {
            val file = File(base, documentId).canonicalFile
            if ((file != base && !file.path.startsWith(base.path + "/")) || hidden(base, file)) {
                throw FileNotFoundException(documentId)
            }
            return file
        }

        /** player-data.json holds the factorio.com login. */
        internal fun hidden(base: File, file: File) =
            file.name.startsWith(".") || (file.parentFile == base && file.name == "player-data.json")

        internal fun isPlainName(name: String) = name.isNotEmpty() && name != "." && name != ".." && '/' !in name

        /** Folders have no extension. */
        internal fun numberedName(name: String, n: Int, isDir: Boolean): String {
            val dot = name.lastIndexOf('.').takeIf { it > 0 && !isDir } ?: name.length
            return name.substring(0, dot) + " ($n)" + name.substring(dot)
        }

        /** Factorio won't start over a mod zip that isn't named as it was released, "helmod_2.4.1.zip". */
        internal fun replacesMod(base: File, file: File) =
            file.parentFile == File(base, "mods") && file.name.endsWith(".zip", ignoreCase = true) && file.isFile

        /** Numbered by this provider before it replaced them, or by a browser's second download. */
        fun unnumberMods(mods: File): List<String> =
            mods.listFiles { f -> f.isFile && NUMBERED_ZIP.matches(f.name) }.orEmpty()
                .groupBy { File(mods, NUMBERED_ZIP.matchEntire(it.name)!!.groupValues[1] + ".zip") }
                .flatMap { (released, copies) ->
                    val all = copies + listOfNotNull(released.takeIf { it.isFile })
                    val newest = all.maxBy { it.lastModified() }
                    val removed = all.filter { it != newest && it.delete() }
                        .map { "mods: ${it.name} removed, an older copy of ${released.name}" }
                    removed + listOfNotNull(
                        "mods: ${newest.name} renamed to ${released.name}".takeIf {
                            newest != released && !released.exists() && newest.renameTo(released)
                        })
                }

        private val NUMBERED_ZIP = Regex("""(.+) \(\d+\)\.zip""", RegexOption.IGNORE_CASE)

        private val TEXT = setOf("json", "ini", "cfg", "lua", "log", "txt", "md")
        private val ROOT_COLUMNS = arrayOf(
            Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY, Root.COLUMN_FLAGS,
            Root.COLUMN_ICON, Root.COLUMN_AVAILABLE_BYTES, Root.COLUMN_MIME_TYPES,
        )
        private val DOCUMENT_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
        )
    }
}
