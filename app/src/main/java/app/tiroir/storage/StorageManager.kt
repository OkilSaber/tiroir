package app.tiroir.storage

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.OutputStream

/** Destination d'un fichier en cours d'écriture. */
class StorageTarget(
    val stream: OutputStream,
    val uri: Uri,
    val displayName: String,
    private val onFinish: () -> Unit,
    private val onAbort: () -> Unit,
) {
    fun finish() {
        stream.close()
        onFinish()
    }

    fun abort() {
        runCatching { stream.close() }
        onAbort()
    }
}

/**
 * Abstrait où et comment sont écrits les médias :
 * 1. dossier SAF choisi par l'utilisateur ;
 * 2. sinon MediaStore Downloads/Tiroir (API 29+) ;
 * 3. sinon dossier app-specific (API 26-28).
 */
class StorageManager(private val context: Context) {
    private val prefs = context.getSharedPreferences("tiroir", Context.MODE_PRIVATE)
    private val resolver get() = context.contentResolver

    /** Dossier SAF choisi, uniquement si la permission persistée est toujours valide. */
    fun treeUri(): Uri? {
        val s = prefs.getString(KEY_TREE, null) ?: return null
        val uri = s.toUri()
        val ok = resolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        return if (ok) uri else null
    }

    fun setTree(uri: Uri) {
        runCatching {
            resolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        prefs.edit { putString(KEY_TREE, uri.toString()) }
    }

    fun clearTree() {
        treeUri()?.let { uri ->
            runCatching {
                resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
        }
        prefs.edit { remove(KEY_TREE) }
    }

    /** Libellé lisible de la destination courante. */
    fun destinationLabel(): String {
        val tree = treeUri()
        if (tree != null) {
            val name = DocumentFile.fromTreeUri(context, tree)?.name
            return name ?: tree.lastPathSegment ?: tree.toString()
        }
        return if (Build.VERSION.SDK_INT >= 29) "Téléchargements/Tiroir" else "Dossier de l'app (Tiroir)"
    }

    fun create(fileName: String, mimeType: String): StorageTarget {
        val tree = treeUri()
        return when {
            tree != null -> createInTree(tree, fileName, mimeType)
            Build.VERSION.SDK_INT >= 29 -> createInMediaStore(fileName, mimeType)
            else -> createInAppDir(fileName)
        }
    }

    private fun createInTree(tree: Uri, fileName: String, mimeType: String): StorageTarget {
        val dir = DocumentFile.fromTreeUri(context, tree)
            ?: throw java.io.IOException("Dossier de destination inaccessible")
        val name = uniqueName(fileName) { dir.findFile(it) != null }
        val doc = dir.createFile(mimeType, name)
            ?: throw java.io.IOException("Impossible de créer le fichier dans le dossier choisi")
        val out = resolver.openOutputStream(doc.uri, "w")
            ?: throw java.io.IOException("Impossible d'écrire dans le dossier choisi")
        return StorageTarget(out, doc.uri, doc.name ?: name, {}, { runCatching { doc.delete() } })
    }

    private fun createInMediaStore(fileName: String, mimeType: String): StorageTarget {
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val name = uniqueName(fileName) { n ->
            resolver.query(
                collection, arrayOf(MediaStore.Downloads._ID),
                "${MediaStore.Downloads.DISPLAY_NAME}=? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                arrayOf(n, "${Environment.DIRECTORY_DOWNLOADS}/$APP_DIR%"), null,
            )?.use { it.moveToFirst() } ?: false
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$APP_DIR")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values)
            ?: throw java.io.IOException("Impossible de créer le fichier (MediaStore)")
        val out = resolver.openOutputStream(uri, "w")
            ?: throw java.io.IOException("Impossible d'écrire le fichier (MediaStore)")
        return StorageTarget(
            out, uri, name,
            onFinish = {
                val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            },
            onAbort = { runCatching { resolver.delete(uri, null, null) } },
        )
    }

    private fun createInAppDir(fileName: String): StorageTarget {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val dir = File(base, APP_DIR).apply { mkdirs() }
        val name = uniqueName(fileName) { File(dir, it).exists() }
        val file = File(dir, name)
        return StorageTarget(file.outputStream(), Uri.fromFile(file), name, {}, { file.delete() })
    }

    /** Supprime le fichier derrière [contentUri] ; ignore s'il n'existe plus. */
    fun delete(contentUri: String) {
        val uri = contentUri.toUri()
        runCatching {
            when {
                uri.scheme == "file" -> uri.path?.let { File(it).delete() }
                DocumentsContract.isDocumentUri(context, uri) -> DocumentsContract.deleteDocument(resolver, uri)
                else -> resolver.delete(uri, null, null)
            }
        }
    }

    private inline fun uniqueName(name: String, exists: (String) -> Boolean): String {
        val clean = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "media" }
        if (!exists(clean)) return clean
        val dot = clean.lastIndexOf('.')
        val stem = if (dot > 0) clean.substring(0, dot) else clean
        val ext = if (dot > 0) clean.substring(dot) else ""
        var i = 1
        while (true) {
            val candidate = "$stem ($i)$ext"
            if (!exists(candidate)) return candidate
            i++
        }
    }

    private companion object {
        const val KEY_TREE = "tree_uri"
        const val APP_DIR = "Tiroir"
    }
}
