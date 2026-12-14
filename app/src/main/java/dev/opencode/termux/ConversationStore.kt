package dev.opencode.termux

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Save / list / import / export session conversations.
 * Local store: filesDir/conversations/*.json
 * Import/export uses Storage Access Framework URIs (no MANAGE_EXTERNAL_STORAGE required).
 */
object ConversationStore {

    data class Conversation(
        val id: String,
        val title: String,
        val mode: String,
        val createdAt: Long,
        val updatedAt: Long,
        val text: String
    )

    private fun dir(context: Context): File {
        val d = File(context.filesDir, "conversations")
        if (!d.exists()) d.mkdirs()
        return d
    }

    private fun fileFor(context: Context, id: String): File =
        File(dir(context), "$id.json")

    fun list(context: Context): List<Conversation> {
        val out = ArrayList<Conversation>()
        val files = dir(context).listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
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

    fun save(
        context: Context,
        text: String,
        mode: String = "session",
        title: String? = null,
        existingId: String? = null
    ): Conversation {
        val now = System.currentTimeMillis()
        val id = existingId ?: UUID.randomUUID().toString()
        val safeTitle = title?.takeIf { it.isNotBlank() }
            ?: defaultTitle(mode, now)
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
        return conv
    }

    fun delete(context: Context, id: String): Boolean {
        val f = fileFor(context, id)
        return !f.exists() || f.delete()
    }

    /** Export conversation body as plain UTF-8 text to a SAF document URI. */
    fun exportText(context: Context, uri: Uri, text: String): Boolean {
        return try {
            context.contentResolver.openOutputStream(uri, "wt")?.use { os ->
                OutputStreamWriter(os, StandardCharsets.UTF_8).use { w ->
                    w.write(text)
                    w.flush()
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Export full conversation metadata + text as JSON. */
    fun exportJson(context: Context, uri: Uri, conversation: Conversation): Boolean {
        return try {
            context.contentResolver.openOutputStream(uri, "wt")?.use { os ->
                OutputStreamWriter(os, StandardCharsets.UTF_8).use { w ->
                    w.write(toJson(conversation).toString(2))
                    w.flush()
                }
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Import from SAF URI. Accepts plain text or JSON with a "text" field.
     * Returns the saved Conversation or null on failure.
     */
    fun importFromUri(context: Context, uri: Uri, mode: String = "imported"): Conversation? {
        return try {
            val raw = context.contentResolver.openInputStream(uri)?.use { ins ->
                BufferedReader(InputStreamReader(ins, StandardCharsets.UTF_8)).readText()
            } ?: return null
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null

            val displayName = queryDisplayName(context, uri) ?: "import"
            if (trimmed.startsWith("{")) {
                try {
                    val obj = JSONObject(trimmed)
                    val text = obj.optString("text", trimmed)
                    val title = obj.optString("title", displayName)
                    val m = obj.optString("mode", mode)
                    return save(context, text = text, mode = m, title = title)
                } catch (_: Exception) {
                    // fall through to plain text
                }
            }
            save(context, text = raw, mode = mode, title = displayName.removeSuffix(".txt").removeSuffix(".json"))
        } catch (_: Exception) {
            null
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
        } catch (_: Exception) {
            null
        }
    }

    private fun defaultTitle(mode: String, at: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        return "$mode ${fmt.format(Date(at))}"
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
        val obj = JSONObject(f.readText(StandardCharsets.UTF_8))
        val text = obj.optString("text", "")
        if (text.isEmpty() && !obj.has("text")) return null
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
        f.parentFile?.mkdirs()
        f.writeText(toJson(c).toString(2), StandardCharsets.UTF_8)
    }
}
