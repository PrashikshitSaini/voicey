package dev.prashikshit.voicey.net

import dev.prashikshit.voicey.data.Correction
import dev.prashikshit.voicey.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Decides, with the cleanup model, which of a user's post-dictation edits were fixes for
 * recurring speech-recognition errors (worth replaying on every future dictation) and which were
 * rewording, grammar or content changes (never learned). Only pairs from [candidates] can come
 * back, so the model can't invent mappings.
 */
internal class LearningJudge(private val settings: Settings) {

    suspend fun judge(
        raw: String,
        inserted: String,
        edited: String,
        candidates: List<Correction>,
    ): List<Correction> = withContext(Dispatchers.IO) {
        if (candidates.isEmpty() || !settings.isReady()) return@withContext emptyList()
        val payload = JSONObject().apply {
            put("model", settings.cleanupModel)
            put("temperature", 0)
            if (settings.cleanupModel.contains("gpt-oss", ignoreCase = true)) {
                put("reasoning_effort", "low")
                if (settings.apiBase.contains("groq.com", ignoreCase = true)) put("include_reasoning", false)
            } else if (settings.cleanupModel.contains("qwen3", ignoreCase = true) &&
                settings.apiBase.contains("groq.com", ignoreCase = true)
            ) {
                put("reasoning_effort", "none")
            }
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", SYSTEM))
                put(JSONObject().put("role", "user").put("content", userMessage(raw, inserted, edited, candidates)))
            })
        }.toString()
        val request = Request.Builder()
            .url("${settings.apiBase.trimEnd('/')}/chat/completions")
            .addHeader("Authorization", "Bearer ${settings.apiKey}")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()
        val response = VoiceyHttp.await(VoiceyHttp.cleanup, request)
        if (!response.isSuccessful) return@withContext emptyList()
        val content = try {
            JSONObject(response.body).optJSONArray("choices")?.optJSONObject(0)
                ?.optJSONObject("message")?.optString("content").orEmpty()
        } catch (_: Exception) {
            ""
        }
        parseDecisions(content, candidates)
    }

    companion object {
        private const val SYSTEM = """You review edits a user made right after voice dictation was typed for them.
Decide which edits fixed a SPEECH-RECOGNITION ERROR THAT WILL HAPPEN AGAIN: a misheard or misspelled name, brand, product, place, technical term or uncommon word, where writing RIGHT instead of WRONG would be correct in almost any future sentence.
Do NOT approve: rewording or changing what they meant (meeting -> call), grammar, tense or plural changes, swaps between ordinary words that depend on the sentence (there -> their, to -> too), punctuation or capitalization style, or anything that is not clearly a recognition mistake.
When unsure, do not approve. Most edits are not worth learning.
Reply with JSON only: {"learn":[{"wrong":"...","right":"..."}]} using pairs copied exactly from CANDIDATES. Reply {"learn":[]} if none qualify."""

        fun userMessage(raw: String, inserted: String, edited: String, candidates: List<Correction>) = buildString {
            appendLine("HEARD (speech recognition): ${raw.take(1_000)}")
            appendLine("TYPED: ${inserted.take(1_000)}")
            appendLine("AFTER USER EDITS (surrounding field text): ${edited.take(1_500)}")
            appendLine("CANDIDATES:")
            candidates.forEach { appendLine("- \"${it.wrong}\" -> \"${it.right}\"") }
        }.trim()

        /** Keeps only approvals that exactly match a candidate (case-insensitive). */
        fun parseDecisions(content: String, candidates: List<Correction>): List<Correction> {
            val start = content.indexOf('{')
            val end = content.lastIndexOf('}')
            if (start < 0 || end <= start) return emptyList()
            val learn = try {
                JSONObject(content.substring(start, end + 1)).optJSONArray("learn") ?: return emptyList()
            } catch (_: Exception) {
                return emptyList()
            }
            return (0 until learn.length()).mapNotNull { i ->
                val o = learn.optJSONObject(i) ?: return@mapNotNull null
                val wrong = o.optString("wrong").trim()
                val right = o.optString("right").trim()
                candidates.firstOrNull {
                    it.wrong.equals(wrong, ignoreCase = true) && it.right.equals(right, ignoreCase = true)
                }
            }.distinct()
        }
    }
}
