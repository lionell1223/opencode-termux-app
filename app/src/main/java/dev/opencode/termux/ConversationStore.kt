package dev.opencode.termux

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Private transcript snapshots used only for local session recovery/diagnostics.
 * There is intentionally no user-facing import or export workflow.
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

    private fun internalDir(context: Context): File =
        File(context.filesDir, "conversations").apply {
            if (!exists() && !mkdirs() && !isDirectory) {
                throw IllegalStateException("Cannot create private transcript directory")
            }
        }

    private fun fileFor(context: Context, id: String): File =
        File(internalDir(context), "$id.json")

    fun save(
        context: Context,
        text: String,
        mode: String = "session",
        title: String? = null,
        existingId: String? = null
    ): Conversation {
        val now = System.currentTimeMillis()
        val id = existingId ?: UUID.randomUUID().toString()
        val target = fileFor(context, id)
        val previousCreatedAt = if (target.isFile) {
            runCatching { JSONObject(target.readText(StandardCharsets.UTF_8)).optLong("createdAt", now) }
                .getOrDefault(now)
        } else now
        val conversation = Conversation(
            id = id,
            title = title?.takeIf { it.isNotBlank() } ?: "$mode session",
            mode = mode,
            createdAt = previousCreatedAt,
            updatedAt = now,
            text = text
        )
        val json = JSONObject()
            .put("id", conversation.id)
            .put("title", conversation.title)
            .put("mode", conversation.mode)
            .put("createdAt", conversation.createdAt)
            .put("updatedAt", conversation.updatedAt)
            .put("text", conversation.text)
            .toString(2)
        val temporary = File(target.parentFile, target.name + ".tmp")
        temporary.writeText(json, StandardCharsets.UTF_8)
        if (target.exists() && !target.delete()) {
            temporary.delete()
            throw IllegalStateException("Cannot replace private transcript snapshot")
        }
        if (!temporary.renameTo(target)) {
            temporary.delete()
            throw IllegalStateException("Cannot finish writing private transcript snapshot")
        }
        return conversation
    }
}
