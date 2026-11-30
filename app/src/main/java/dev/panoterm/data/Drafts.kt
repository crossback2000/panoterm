package dev.panoterm.data

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray

/**
 * The prompt composer's unsent draft (one per host) and the prompts sent from it (newest first,
 * shared by all hosts). Local only, like everything else; not part of the backup.
 */
class Drafts(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("composer", Context.MODE_PRIVATE)

    fun draft(hostId: String): String = prefs.getString("draft_$hostId", "") ?: ""

    fun saveDraft(hostId: String, text: String) = prefs.edit {
        if (text.isBlank()) remove("draft_$hostId") else putString("draft_$hostId", text)
    }

    fun history(): List<String> = runCatching {
        val arr = JSONArray(prefs.getString("history", "[]"))
        (0 until arr.length()).map { arr.getString(it) }
    }.getOrDefault(emptyList())

    /** Records a sent prompt: moved to the top if it was there already, oldest dropped past [MAX]. */
    fun addHistory(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        val next = (listOf(t) + history().filter { it != t }).take(MAX)
        prefs.edit { putString("history", JSONArray(next).toString()) }
    }

    fun removeHistory(text: String) =
        prefs.edit { putString("history", JSONArray(history().filter { it != text }).toString()) }

    companion object {
        const val MAX = 30
    }
}
