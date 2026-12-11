package dev.prashikshit.voicey.service

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.io.IOException
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Instant" transcription: Android's own speech recognizer (on-device when the phone has one)
 * transcribes while the user speaks, so only the last moment is left when they stop. Voicey's
 * recorder feeds it the same PCM it writes to the WAV, through a pipe, so mic routing (Bluetooth
 * included) is unchanged and the recording stays available for a Whisper fallback.
 *
 * Approach adapted from OpenCode for Android's DictationClient (MIT, anomalyco/opencode-mobile).
 * All recognizer calls run on the main thread; [write] is called from the capture thread.
 * Only [start] creates one, and it returns null below Android 13 (no external audio source).
 */
internal class OnDeviceTranscriber private constructor(
    private val recognizer: SpeechRecognizer,
    private val readEnd: ParcelFileDescriptor,
    writeEnd: ParcelFileDescriptor,
    val onDevice: Boolean,
    val languageTag: String,
) {
    private val segments = StringBuilder()
    private var lastPartial = ""
    private val done = CompletableDeferred<Boolean>()
    private var destroyed = false

    /** Main thread: the recognizer's error code when it failed, for the fallback message. */
    var errorCode: Int? = null
        private set

    private val queue = LinkedBlockingQueue<ByteArray>()
    @Volatile
    private var inputClosed = false

    // The capture thread must never block on a slow reader, so a small thread drains the queue.
    private val writer = thread(name = "voicey-ondevice-pipe", isDaemon = true) {
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(writeEnd).use { out ->
                while (true) {
                    val bytes = queue.take()
                    if (bytes === END) break
                    out.write(bytes)
                }
            }
        } catch (_: IOException) {
            // Recognizer went away; the result (or its absence) decides what happens next.
        } catch (_: InterruptedException) {
        }
    }

    /** Capture thread. Copies: the recorder reuses its buffer. */
    fun write(chunk: ByteArray, length: Int) {
        if (!inputClosed && length > 0) queue.offer(chunk.copyOf(length))
    }

    private fun closeInput() {
        if (inputClosed) return
        inputClosed = true
        queue.offer(END)
    }

    /**
     * Main thread. Ends the audio and waits up to [timeoutMs] for the final text. Returns null when
     * the recognizer failed or heard nothing, so the caller can fall back to Whisper on the WAV.
     */
    suspend fun finish(timeoutMs: Long): String? {
        closeInput()
        val completed = withTimeoutOrNull(timeoutMs) { done.await() }
        // A partial that arrived after the last finalized segment holds the final words the user
        // said just before stopping; it is never covered by a segment, so keep it.
        append(lastPartial.trim())
        val text = segments.toString().trim()
        destroy()
        return when {
            completed == false -> null
            text.isBlank() -> null
            else -> text
        }
    }

    /** Main thread. Discards everything. */
    fun cancel() {
        closeInput()
        if (!destroyed) runCatching { recognizer.cancel() }
        destroy()
    }

    private fun destroy() {
        if (destroyed) return
        destroyed = true
        runCatching { recognizer.destroy() }
        runCatching { readEnd.close() }
        done.complete(false)
    }

    /** Main thread. A finalized piece of text; it supersedes the in-progress partial. */
    private fun append(text: String) {
        lastPartial = ""
        if (text.isEmpty()) return
        if (segments.isNotEmpty()) segments.append(' ')
        segments.append(text)
    }

    private val listener = object : RecognitionListener {
        private fun text(bundle: Bundle?) =
            bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()

        override fun onPartialResults(partialResults: Bundle?) {
            text(partialResults).takeIf { it.isNotEmpty() }?.let { lastPartial = it }
        }

        override fun onSegmentResults(segmentResults: Bundle) = append(text(segmentResults))

        override fun onEndOfSegmentedSession() {
            done.complete(true)
        }

        override fun onResults(results: Bundle?) {
            append(text(results))
            done.complete(true)
        }

        override fun onError(error: Int) {
            when (error) {
                // Silence or the input simply ended: whatever was recognized stands.
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                SpeechRecognizer.ERROR_CLIENT -> done.complete(true)
                else -> {
                    errorCode = error
                    done.complete(false)
                }
            }
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    companion object {
        private val END = ByteArray(0)
        private const val MAX_HINTS = 100
        private var downloadRequested = false

        fun isLanguageMissing(code: Int?) =
            code == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE || code == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED

        /** Voicey stores an ISO-639-1 code; the recognizer wants a locale tag such as en-IN. */
        fun languageTag(language: String): String {
            val device = Locale.getDefault()
            if (language.isBlank() || language.equals(device.language, ignoreCase = true)) {
                return device.toLanguageTag()
            }
            return if (device.country.isNotEmpty()) "$language-${device.country}" else language
        }

        /** Main thread. Null when this phone has no usable recognizer (Voicey then uses Whisper). */
        fun start(context: Context, language: String, vocabulary: List<String>): OnDeviceTranscriber? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
            val onDevice = SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            if (!onDevice && !SpeechRecognizer.isRecognitionAvailable(context)) return null
            val recognizer = try {
                if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                else SpeechRecognizer.createSpeechRecognizer(context)
            } catch (_: RuntimeException) {
                return null
            }
            val pipe = ParcelFileDescriptor.createPipe()
            val tag = languageTag(language)
            val transcriber = OnDeviceTranscriber(recognizer, pipe[0], pipe[1], onDevice, tag)
            return try {
                recognizer.setRecognitionListener(transcriber.listener)
                recognizer.startListening(
                    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
                        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16_000)
                        // One session for the whole recording; it ends when the pipe closes.
                        .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                        .apply {
                            // The user's Dictionary words as recognition hints (names, brands).
                            // Recognizers that don't support biasing ignore it.
                            val hints = vocabulary.map(String::trim).filter(String::isNotEmpty).take(MAX_HINTS)
                            if (hints.isNotEmpty()) {
                                putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(hints))
                            }
                        },
                )
                transcriber
            } catch (_: RuntimeException) {
                transcriber.cancel()
                null
            }
        }

        /** Main thread. Asks Android once per process to download the on-device language pack. */
        fun requestLanguageDownload(context: Context, tag: String) {
            if (downloadRequested || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
            downloadRequested = true
            runCatching {
                val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                recognizer.triggerModelDownload(
                    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag),
                )
                recognizer.destroy()
            }
        }
    }
}
