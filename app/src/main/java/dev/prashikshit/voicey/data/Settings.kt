package dev.prashikshit.voicey.data

import android.content.Context

/**
 * User-configurable settings. Persisted to EncryptedSharedPreferences via [KeyStore].
 *
 * Defaults match Groq Cloud, since it's the free-tier provider FreeFlow uses on macOS.
 * Any OpenAI-compatible base URL works — set the API base + model strings accordingly.
 */
data class Settings(
    val apiBase: String,
    val apiKey: String,
    val transcriptionModel: String,
    val cleanupModel: String,
    val vocabulary: List<String>,
    val systemPrompt: String,
    val holdToTalk: Boolean,
    /** ISO-639-1 language code (e.g. "en", "hi", "es"), or blank for multilingual
     *  auto-detection. Pinning suppresses language-detection errors on short clips. */
    val language: String,
    /** Show the pill only while a keyboard is open (requires the accessibility service). */
    val showOnlyWhileTyping: Boolean,
    /** Play the gentle start/stop recording cues. */
    val soundFeedback: Boolean,
    /** Learn spelling fixes the user makes right after a dictation lands. */
    val learnCorrections: Boolean,
    /** Refuse clipboard-backed paste, even when an editor rejects direct accessibility writes. */
    val neverUseClipboard: Boolean,
    /** Let cleanup adapt structure to email, messaging, notes, and document apps. */
    val smartFormatting: Boolean,
    /** Show an opt-in, temporary draft by making extra short transcription requests. */
    val liveDraftPreview: Boolean,
    /** Whether the extra-request disclosure was acknowledged at least once. */
    val liveDraftPreviewDisclosureAccepted: Boolean,
    /** "auto", "phone", or a stable device key (see MicrophoneDevices.stableKey). */
    val microphoneSelection: String = "auto",
    /** Use the fixed icon-only edge-snapping bubble instead of the full pill. */
    val compactBubble: Boolean = false,
    /** Last compact-bubble edge; position fields are maintained by the service. */
    val compactBubbleEdgeRight: Boolean = false,
    /** Device-independent compact-bubble vertical position, from top (0) to bottom (1). */
    val compactBubbleVerticalFraction: Float = 0.5f,
    /** Restore the bubble after a reboot or an app update. */
    val startAutomatically: Boolean = true,
) {
    fun isReady(): Boolean = apiKey.isNotBlank() && apiBase.isNotBlank()

    companion object {
        const val DEFAULT_API_BASE = "https://api.groq.com/openai/v1"
        const val DEFAULT_TRANSCRIPTION_MODEL = "whisper-large-v3-turbo"
        const val DEFAULT_CLEANUP_MODEL = "openai/gpt-oss-20b"
        /** Empty means provider-side language detection (multilingual mode). */
        const val DEFAULT_LANGUAGE = "en"

        /**
         * Dropdown suggestions for the model fields (Groq catalog; both fields stay
         * free-text for other providers). Ordered fast → best. Qwen 3.8 is a reasoning model;
         * PostProcessor turns its reasoning off (reasoning_effort=none) so it answers directly,
         * and still strips any <think> block defensively. It is a Groq preview model.
         */
        val TRANSCRIPTION_MODEL_SUGGESTIONS = listOf(
            "whisper-large-v3-turbo",
            "whisper-large-v3",
            ON_DEVICE_TRANSCRIPTION,
        )

        /**
         * Pseudo-model: Android's own recognizer transcribes while the user speaks ("instant").
         * Falls back to [DEFAULT_TRANSCRIPTION_MODEL] on Groq when it fails or hears nothing.
         */
        const val ON_DEVICE_TRANSCRIPTION = "android-on-device-instant"
        val CLEANUP_MODEL_SUGGESTIONS = listOf(
            "openai/gpt-oss-20b",
            "openai/gpt-oss-120b",
            "qwen/qwen3.8-27b",
        )

        /**
         * Groq free/developer-tier shutdowns published in June 2026. We preserve a
         * user's saved choice rather than silently changing their dictation output,
         * but SettingsActivity uses this map to show a migration warning.
         */
        val DEPRECATED_GROQ_CLEANUP_MODELS = mapOf(
            "llama-3.1-8b-instant" to "Groq shutdown Aug 16, 2026 · switch to openai/gpt-oss-20b",
            "llama-3.3-70b-versatile" to "Groq shutdown Aug 16, 2026 · switch to openai/gpt-oss-120b",
            "meta-llama/llama-4-scout-17b-16e-instruct" to "Deprecated by Groq · switch to openai/gpt-oss-120b",
        )

        /**
         * Default cleanup prompt. Lifted with light edits from FreeFlow's simple post-processing prompt
         * (MIT-licensed). Keeps cleanup literal and avoids hallucinated names.
         */
        const val DEFAULT_SYSTEM_PROMPT = """You are a dictation post-processor. You receive raw speech-to-text output and return clean text ready to be typed into an application.

Your job:
- Remove filler words (um, uh, you know, like) unless they carry meaning.
- Resolve explicit spoken self-corrections by keeping the final choice. For example, "4:30—no, actually 5:30" should contain only 5:30 in the result.
- Fix spelling, grammar, and punctuation errors.
- Preserve the language or languages the speaker used. Never translate unless explicitly asked.
- When the transcript contains a word that is a close misspelling of a name or term from the context or custom vocabulary, correct the spelling. Never insert names or terms from context that the speaker did not say.
- Preserve the speaker's intent, tone, and meaning exactly.
- Strip Whisper hallucinations. If the transcript begins or ends with stock YouTube-style phrases that the user did not say — for example "Subscribe", "Thanks for watching", "Like and subscribe", "Search history", "History of", or similar AI-generated boilerplate — remove them entirely.

Output rules:
- Return ONLY the cleaned transcript text, nothing else. Never output preambles like "Here is the cleaned transcript:".
- If the transcription is empty (or only contained hallucinated boilerplate), return exactly: EMPTY
- Do not add words, names, or content that are not in the transcription.
- Do not change the meaning of what was said."""

        fun load(context: Context): Settings {
            val store = KeyStore(context)
            return Settings(
                apiBase = store.getString(KEY_API_BASE, DEFAULT_API_BASE),
                apiKey = store.getString(KEY_API_KEY, ""),
                transcriptionModel = store.getString(KEY_TRANSCRIPTION_MODEL, DEFAULT_TRANSCRIPTION_MODEL),
                cleanupModel = store.getString(KEY_CLEANUP_MODEL, DEFAULT_CLEANUP_MODEL),
                vocabulary = store.getString(KEY_VOCABULARY, "")
                    .lineSequence()
                    .map(String::trim)
                    .filter(String::isNotEmpty)
                    .toList(),
                systemPrompt = store.getString(KEY_SYSTEM_PROMPT, DEFAULT_SYSTEM_PROMPT),
                holdToTalk = store.getBoolean(KEY_HOLD_TO_TALK, true),
                language = store.getString(KEY_LANGUAGE, DEFAULT_LANGUAGE),
                showOnlyWhileTyping = store.getBoolean(KEY_SHOW_ONLY_WHILE_TYPING, true),
                soundFeedback = store.getBoolean(KEY_SOUND_FEEDBACK, true),
                learnCorrections = store.getBoolean(KEY_LEARN_CORRECTIONS, true),
                neverUseClipboard = store.getBoolean(KEY_NEVER_USE_CLIPBOARD, false),
                smartFormatting = store.getBoolean(KEY_SMART_FORMATTING, true),
                liveDraftPreview = store.getBoolean(KEY_LIVE_DRAFT_PREVIEW, false),
                liveDraftPreviewDisclosureAccepted = store.getBoolean(
                    KEY_LIVE_DRAFT_PREVIEW_DISCLOSURE_ACCEPTED,
                    false,
                ),
                microphoneSelection = store.getString(KEY_MICROPHONE_SELECTION, "auto"),
                compactBubble = store.getBoolean(KEY_COMPACT_BUBBLE, false),
                compactBubbleEdgeRight = store.getString(KEY_COMPACT_BUBBLE_EDGE_RIGHT, "false").toBoolean(),
                compactBubbleVerticalFraction = (store.getString(KEY_COMPACT_BUBBLE_VERTICAL_FRACTION, "0.5")
                    .toFloatOrNull() ?: 0.5f).coerceIn(0f, 1f),
                startAutomatically = store.getBoolean(KEY_START_AUTOMATICALLY, true),
            )
        }

        fun save(context: Context, settings: Settings) {
            val store = KeyStore(context)
            store.putString(KEY_API_BASE, settings.apiBase.trim())
            store.putString(KEY_API_KEY, settings.apiKey.trim())
            store.putString(KEY_TRANSCRIPTION_MODEL, settings.transcriptionModel.trim())
            store.putString(KEY_CLEANUP_MODEL, settings.cleanupModel.trim())
            store.putString(KEY_VOCABULARY, settings.vocabulary.joinToString("\n"))
            store.putString(KEY_SYSTEM_PROMPT, settings.systemPrompt)
            store.putBoolean(KEY_HOLD_TO_TALK, settings.holdToTalk)
            // Blank is intentional: omitting Whisper's language parameter enables
            // multilingual auto-detection. A pinned ISO code is stored verbatim.
            store.putString(KEY_LANGUAGE, settings.language.trim())
            store.putBoolean(KEY_SHOW_ONLY_WHILE_TYPING, settings.showOnlyWhileTyping)
            store.putBoolean(KEY_SOUND_FEEDBACK, settings.soundFeedback)
            store.putBoolean(KEY_LEARN_CORRECTIONS, settings.learnCorrections)
            store.putBoolean(KEY_NEVER_USE_CLIPBOARD, settings.neverUseClipboard)
            store.putBoolean(KEY_SMART_FORMATTING, settings.smartFormatting)
            store.putBoolean(KEY_LIVE_DRAFT_PREVIEW, settings.liveDraftPreview)
            store.putBoolean(
                KEY_LIVE_DRAFT_PREVIEW_DISCLOSURE_ACCEPTED,
                settings.liveDraftPreviewDisclosureAccepted,
            )
            store.putString(KEY_MICROPHONE_SELECTION, settings.microphoneSelection)
            store.putBoolean(KEY_COMPACT_BUBBLE, settings.compactBubble)
            store.putString(KEY_COMPACT_BUBBLE_EDGE_RIGHT, settings.compactBubbleEdgeRight.toString())
            store.putString(KEY_COMPACT_BUBBLE_VERTICAL_FRACTION, settings.compactBubbleVerticalFraction
                .coerceIn(0f, 1f).toString())
            store.putBoolean(KEY_START_AUTOMATICALLY, settings.startAutomatically)
        }

        fun saveCompactPosition(context: Context, edgeRight: Boolean, verticalFraction: Float) {
            KeyStore(context).edit {
                putString(KEY_COMPACT_BUBBLE_EDGE_RIGHT, edgeRight.toString())
                putString(KEY_COMPACT_BUBBLE_VERTICAL_FRACTION, verticalFraction.coerceIn(0f, 1f).toString())
            }
        }

        /**
         * Whether the user last left the bubble running. Kept outside [Settings] so the
         * settings form never overwrites it with a stale snapshot.
         */
        fun isBubbleWanted(context: Context): Boolean =
            KeyStore(context).getBoolean(KEY_BUBBLE_WANTED, false)

        fun setBubbleWanted(context: Context, wanted: Boolean) {
            KeyStore(context).putBoolean(KEY_BUBBLE_WANTED, wanted)
        }

        private const val KEY_API_BASE = "api_base"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_TRANSCRIPTION_MODEL = "transcription_model"
        private const val KEY_CLEANUP_MODEL = "cleanup_model"
        private const val KEY_VOCABULARY = "vocabulary"
        private const val KEY_SYSTEM_PROMPT = "system_prompt"
        private const val KEY_HOLD_TO_TALK = "hold_to_talk"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_SHOW_ONLY_WHILE_TYPING = "show_only_while_typing"
        private const val KEY_SOUND_FEEDBACK = "sound_feedback"
        private const val KEY_LEARN_CORRECTIONS = "learn_corrections"
        private const val KEY_NEVER_USE_CLIPBOARD = "never_use_clipboard"
        private const val KEY_SMART_FORMATTING = "smart_formatting"
        private const val KEY_LIVE_DRAFT_PREVIEW = "live_draft_preview"
        private const val KEY_LIVE_DRAFT_PREVIEW_DISCLOSURE_ACCEPTED =
            "live_draft_preview_disclosure_accepted"
        private const val KEY_MICROPHONE_SELECTION = "microphone_selection"
        private const val KEY_COMPACT_BUBBLE = "compact_bubble"
        private const val KEY_COMPACT_BUBBLE_EDGE_RIGHT = "compact_bubble_edge_right"
        private const val KEY_COMPACT_BUBBLE_VERTICAL_FRACTION = "compact_bubble_vertical_fraction"
        private const val KEY_START_AUTOMATICALLY = "start_automatically"
        private const val KEY_BUBBLE_WANTED = "bubble_wanted"
    }
}
