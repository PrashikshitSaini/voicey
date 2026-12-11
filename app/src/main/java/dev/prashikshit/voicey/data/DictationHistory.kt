package dev.prashikshit.voicey.data

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Private, on-device record of recent dictations: what was heard, what was typed, what the user
 * edited it into, and what (if anything) was learned. It is what the background learner reasons
 * over. Kept in no-backup app storage, never uploaded, and trimmed to [MAX_ENTRIES] / [MAX_AGE_MS].
 * Call from a background thread.
 */
class DictationHistory(context: Context) {
    private val file = File(context.applicationContext.noBackupFilesDir, FILE_NAME)

    data class Entry(
        val id: Long,
        val timeMs: Long,
        val app: String,
        val raw: String,
        val inserted: String,
        val edited: String? = null,
        val learned: List<Correction> = emptyList(),
        val verdict: String? = null,
    )

    fun add(app: String, raw: String, inserted: String): Long = synchronized(LOCK) {
        val now = System.currentTimeMillis()
        val id = now
        write(read() + Entry(id, now, app, raw, inserted))
        id
    }

    fun recordOutcome(id: Long, edited: String?, learned: List<Correction>, verdict: String) = synchronized(LOCK) {
        write(read().map { if (it.id == id) it.copy(edited = edited, learned = learned, verdict = verdict) else it })
    }

    fun all(): List<Entry> = synchronized(LOCK) { read() }

    fun clear() = synchronized(LOCK) { file.delete() }

    private fun read(): List<Entry> {
        if (!file.exists()) return emptyList()
        val cutoff = System.currentTimeMillis() - MAX_AGE_MS
        return try {
            val array = JSONArray(file.readText())
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val learned = o.optJSONArray("learned")?.let { list ->
                    (0 until list.length()).mapNotNull { j ->
                        list.optJSONObject(j)?.let { Correction(it.optString("w"), it.optString("r")) }
                    }
                }.orEmpty()
                Entry(
                    id = o.optLong("id"),
                    timeMs = o.optLong("t"),
                    app = o.optString("app"),
                    raw = o.optString("raw"),
                    inserted = o.optString("inserted"),
                    edited = if (o.has("edited")) o.optString("edited") else null,
                    learned = learned,
                    verdict = if (o.has("verdict")) o.optString("verdict") else null,
                )
            }.filter { it.timeMs >= cutoff }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun write(entries: List<Entry>) {
        val array = JSONArray()
        entries.takeLast(MAX_ENTRIES).forEach { e ->
            array.put(
                JSONObject().apply {
                    put("id", e.id)
                    put("t", e.timeMs)
                    put("app", e.app)
                    put("raw", e.raw)
                    put("inserted", e.inserted)
                    e.edited?.let { put("edited", it) }
                    if (e.learned.isNotEmpty()) {
                        put("learned", JSONArray().apply {
                            e.learned.forEach { put(JSONObject().put("w", it.wrong).put("r", it.right)) }
                        })
                    }
                    e.verdict?.let { put("verdict", it) }
                },
            )
        }
        try {
            val tmp = File(file.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(array.toString())
            tmp.renameTo(file)
        } catch (_: Exception) {
            // History is best-effort; dictation and learning never depend on it being saved.
        }
    }

    private companion object {
        const val FILE_NAME = "dictation_history.json"
        const val MAX_ENTRIES = 100
        const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
        val LOCK = Any()
    }
}
