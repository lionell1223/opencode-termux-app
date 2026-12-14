package dev.opencode.termux

import android.content.Context
import android.os.Environment
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

// Conversation save + bulk import/export with no file picker.
// Internal store: filesDir/conversations/ (json files)
// Shared folder: /sdcard/OpenCodeTermux/conversations/ when all-files access granted
// Fallback: context.getExternalFilesDir()/OpenCodeTermux/conversations/
// Export all / Import all operate on every file in the shared folder automatically.
object ConversationStore {

    data class Conversation(
        val id: String,
        val title: String,
        val mode: String,
        val createdAt: Long,
        val updatedAt: Long,
        val text: String
    )

    data class BulkResult(
        val ok: Int,
        val failed: Int,
        val path: String,
        val message: String
    )

    private const val FOLDER_NAME = "OpenCodeTermux/conversations"

    private fun internalDir(context: Context): File {
        val d = File(context.filesDir, "conversations")
        if (!d.exists()) d.mkdirs()
        return d
    }

    private fun fileFor(context: Context, id: String): File =
        File(internalDir(context), "$id.json")

    // Preferred public export/import directory.
    // Uses /sdcard when StorageAccess is granted; otherwise app external files dir.
    fun publicDir(context: Context): File {
        val root = if (StorageAccess.hasAccess(context)) {
            StorageAccess.storageRoot(context)
                ?: Environment.getExternalStorageDirectory()
        } else {
            null
        }
        val base = if (root != null && root.exists()) {
            File(root, FOLDER_NAME)
        } else {
            File(context.getExternalFilesDir(null) ?: context.filesDir, FOLDER_NAME)
        }
        if (!base.exists()) base.mkdirs()
        return base
    }

    fun publicPath(context: Context): String = publicDir(context).absolutePath

    fun list(context: Context): List<Conversation> {
        val out = ArrayList<Conversation>()
        val files = internalDir(context).listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?: return emptyList()
        for (f in files) {
            try {
                val c = readFile(f) ?: continue
                out.add(c)
            } catch (_: Exception) {
            }
        }
        return out.sortedByDescending { it.updatedAt }
    }

    fun get(context: Context, id: String): Conversation? {
        val f = fileFor(context, id)
        if (!f.isFile) return null
        return try {
            readFile(f)
        } catch (_: Exception) {
            null
        }
    }

    // Save to internal store and mirror to the public folder (json + txt).
    fun save(
        context: Context,
        text: String,
        mode: String = "session",
        title: String? = null,
        existingId: String? = null
    ): Conversation {
        val now = System.currentTimeMillis()
        val id = existingId ?: UUID.randomUUID().toString()
        val safeTitle = title?.takeIf { it.isNotBlank() } ?: defaultTitle(mode, now)
        val created = get(context, id)?.createdAt ?: now
        val conv = Conversation(
            id = id,
            title = safeTitle,
            mode = mode,
            createdAt = created,
            updatedAt = now,
            text = text
        )
        writeFile(fileFor(context, id), conv)
        runCatching { mirrorToPublic(context, conv) }
        return conv
    }

    fun delete(context: Context, id: String): Boolean {
        val f = fileFor(context, id)
        val ok = !f.exists() || f.delete()
        val pub = publicDir(context)
        pub.listFiles()?.forEach { file ->
            if (file.name.contains(id.take(8)) || file.nameWithoutExtension == id) {
                runCatching { file.delete() }
            }
        }
        return ok
    }

    // Export all saved conversations to the public folder (json + txt). No picker.
    fun exportAll(context: Context): BulkResult {
        val dest = publicDir(context)
        if (!dest.exists() && !dest.mkdirs()) {
            return BulkResult(0, 1, dest.absolutePath, "Cannot create ${dest.absolutePath}")
        }
        val items = list(context)
        if (items.isEmpty()) {
            return BulkResult(0, 0, dest.absolutePath, "No conversations to export → ${dest.absolutePath}")
        }
        var ok = 0
        var failed = 0
        for (c in items) {
            try {
                mirrorToPublic(context, c)
                ok++
            } catch (_: Exception) {
                failed++
            }
        }
        return BulkResult(
            ok = ok,
            failed = failed,
            path = dest.absolutePath,
            message = "Exported $ok file set(s) → ${dest.absolutePath}" +
                if (failed > 0) " ($failed failed)" else ""
        )
    }

    // Import all json/txt files from the public folder into the internal store. No picker.
    fun importAll(context: Context): BulkResult {
        val src = publicDir(context)
        if (!src.isDirectory) {
            src.mkdirs()
            return BulkResult(0, 0, src.absolutePath, "Folder empty/created → ${src.absolutePath}")
        }
        val files = src.listFiles { f ->
            f.isFile && (f.name.endsWith(".json", true) || f.name.endsWith(".txt", true))
        } ?: emptyArray()
        if (files.isEmpty()) {
            return BulkResult(0, 0, src.absolutePath, "No .json/.txt in ${src.absolutePath}")
        }
        var ok = 0
        var failed = 0
        val seenText = HashSet<String>()
        for (f in files.sortedBy { it.name }) {
            try {
                val conv = when {
                    f.name.endsWith(".json", true) -> readFile(f)
                    else -> {
                        val text = f.readText(StandardCharsets.UTF_8)
                        if (text.isBlank()) null
                        else Conversation(
                            id = UUID.randomUUID().toString(),
                            title = f.nameWithoutExtension,
                            mode = "imported",
                            createdAt = f.lastModified(),
                            updatedAt = System.currentTimeMillis(),
                            text = text
                        )
                    }
                }
                if (conv == null || conv.text.isBlank()) {
                    failed++
                    continue
                }
                val key = conv.text.hashCode().toString() + ":" + conv.text.length
                if (key in seenText) continue
                seenText.add(key)
                writeFile(fileFor(context, conv.id), conv)
                ok++
            } catch (_: Exception) {
                failed++
            }
        }
        return BulkResult(
            ok = ok,
            failed = failed,
            path = src.absolutePath,
            message = "Imported $ok → internal store from ${src.absolutePath}" +
                if (failed > 0) " ($failed failed)" else ""
        )
    }

    fun exportOne(context: Context, conversation: Conversation): BulkResult {
        return try {
            mirrorToPublic(context, conversation)
            val dest = publicDir(context)
            BulkResult(1, 0, dest.absolutePath, "Exported ${conversation.title} → ${dest.absolutePath}")
        } catch (e: Exception) {
            BulkResult(0, 1, publicPath(context), "Export failed: ${e.message}")
        }
    }

    private fun mirrorToPublic(context: Context, c: Conversation) {
        val dest = publicDir(context)
        if (!dest.exists() && !dest.mkdirs()) {
            throw IllegalStateException("Cannot create export folder: " + dest.absolutePath)
        }
        val base = safeFileName(c.title, c.id)
        atomicWrite(File(dest, "$base.json"), toJson(c).toString(2))
        atomicWrite(File(dest, "$base.txt"), c.text)
    }

    private fun safeFileName(title: String, id: String): String {
        val cleaned = title.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_')
        val base = if (cleaned.isBlank()) id.take(8) else cleaned.take(48)
        return "${base}_${id.take(8)}"
    }

    private fun defaultTitle(mode: String, at: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US)
        return "${mode}_${fmt.format(Date(at))}"
    }

    private fun toJson(c: Conversation): JSONObject {
        return JSONObject()
            .put("id", c.id)
            .put("title", c.title)
            .put("mode", c.mode)
            .put("createdAt", c.createdAt)
            .put("updatedAt", c.updatedAt)
            .put("text", c.text)
    }

    private fun readFile(f: File): Conversation? {
        val raw = f.readText(StandardCharsets.UTF_8)
        if (raw.isBlank()) return null
        if (!raw.trimStart().startsWith("{")) {
            return Conversation(
                id = f.nameWithoutExtension,
                title = f.nameWithoutExtension,
                mode = "imported",
                createdAt = f.lastModified(),
                updatedAt = f.lastModified(),
                text = raw
            )
        }
        val obj = JSONObject(raw)
        val text = obj.optString("text", "")
        return Conversation(
            id = obj.optString("id", f.nameWithoutExtension),
            title = obj.optString("title", f.nameWithoutExtension),
            mode = obj.optString("mode", "session"),
            createdAt = obj.optLong("createdAt", f.lastModified()),
            updatedAt = obj.optLong("updatedAt", f.lastModified()),
            text = text
        )
    }

    private fun writeFile(f: File, c: Conversation) {
        atomicWrite(f, toJson(c).toString(2))
    }

    private fun atomicWrite(file: File, content: String) {
        val parent = file.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IllegalStateException("Cannot create folder: " + parent.absolutePath)
        }
        val temporary = File(parent, file.name + ".tmp")
        temporary.writeText(content, StandardCharsets.UTF_8)
        if (file.exists() && !file.delete()) {
            temporary.delete()
            throw IllegalStateException("Cannot replace file: " + file.absolutePath)
        }
        if (!temporary.renameTo(file)) {
            temporary.delete()
            throw IllegalStateException("Cannot finish writing file: " + file.absolutePath)
        }
    }
}
