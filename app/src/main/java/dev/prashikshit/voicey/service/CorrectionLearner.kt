package dev.prashikshit.voicey.service

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import dev.prashikshit.voicey.R
import dev.prashikshit.voicey.data.Correction
import dev.prashikshit.voicey.data.DictationHistory
import dev.prashikshit.voicey.data.LearnedCorrections
import dev.prashikshit.voicey.data.Settings
import dev.prashikshit.voicey.net.LearningJudge
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Learns spellings the user fixes after a dictation — deliberately, not word by word.
 *
 * 1. Every dictation is recorded in the private [DictationHistory] (heard, typed).
 * 2. The field is watched for about a minute after the user's last edit (or until the keyboard
 *    closes / the next dictation), and only the final edited text counts.
 * 3. A rewrite (most dictated words gone) is never learned. Otherwise the word-level replacements
 *    that look like misrecognitions become candidates, and [LearningJudge] (the cleanup model)
 *    decides in the background which are recurring recognition errors worth learning.
 */
object CorrectionLearner {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val timeoutRunnable = Runnable { finalizeSession() }
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "voicey-learner").apply { isDaemon = true } }
    private var session: Session? = null

    @Volatile
    private var feedbackListener: ((List<Correction>) -> Unit)? = null

    private class HistoryId {
        @Volatile var value = 0L
    }

    private class Session(
        val appContext: Context,
        val packageName: String,
        val startedAtMs: Long,
        val raw: String,
        val inserted: String,
        val learnableTokens: Set<String>,
        var referenceText: String,
        val historyId: HistoryId,
        var latestText: String? = null,
        var baselineObserved: Boolean = false,
    )

    fun setFeedbackListener(listener: ((List<Correction>) -> Unit)?) {
        feedbackListener = listener
    }

    /** Main thread. Opens a learning window; the previous dictation's window settles first. */
    fun onTextInserted(
        context: Context,
        raw: String,
        inserted: String,
        packageName: String,
        textBefore: String,
        textAfter: String,
    ) {
        finalizeSession()
        val appContext = context.applicationContext
        val historyId = HistoryId()
        worker.execute {
            historyId.value = DictationHistory(appContext).add(packageName, raw, inserted)
        }
        if (packageName.isBlank()) return
        val tokens = CorrectionDetector.tokenize(inserted).mapTo(mutableSetOf()) { it.lowercase() }
        if (tokens.isEmpty()) return
        session = Session(
            appContext = appContext,
            packageName = packageName,
            startedAtMs = SystemClock.elapsedRealtime(),
            raw = raw,
            inserted = inserted,
            learnableTokens = tokens,
            referenceText = "$textBefore$inserted$textAfter",
            historyId = historyId,
        )
        scheduleTimeout()
    }

    /** Lets the accessibility service avoid fetching event.source outside an active session. */
    fun wantsTextFrom(packageName: String?): Boolean =
        session?.packageName != null && session?.packageName == packageName

    /** Main thread: every observable text change in the field Voicey just wrote. */
    fun onTextChanged(packageName: String?, text: String) {
        val active = session ?: return
        if (packageName != active.packageName) return
        // The insertion itself usually arrives just after onTextInserted(). Adopt it as the exact
        // baseline unless it already contains a replacement or deletion by the user.
        val elapsed = SystemClock.elapsedRealtime() - active.startedAtMs
        if (!active.baselineObserved && elapsed <= INSERTION_SETTLE_MS) {
            val replaced = CorrectionDetector.detect(active.referenceText, text, active.learnableTokens).isNotEmpty()
            val shorter = CorrectionDetector.tokenize(text).size < CorrectionDetector.tokenize(active.referenceText).size
            if (!replaced && !shorter) {
                active.referenceText = text
                active.baselineObserved = true
                scheduleTimeout()
                return
            }
        }
        active.baselineObserved = true
        active.latestText = text
        scheduleTimeout()
    }

    /** Keyboard dismissal ends the editing pass. */
    fun onKeyboardClosed() {
        finalizeSession()
    }

    /** Removes a just-learned batch after the user taps Undo. */
    fun forget(context: Context, corrections: List<Correction>) {
        if (corrections.isEmpty()) return
        val appContext = context.applicationContext
        worker.execute {
            val store = LearnedCorrections(appContext)
            corrections.forEach { store.delete(it.wrong) }
            mainHandler.post {
                Toast.makeText(appContext, R.string.correction_forgotten, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun scheduleTimeout() {
        mainHandler.removeCallbacks(timeoutRunnable)
        mainHandler.postDelayed(timeoutRunnable, SESSION_TIMEOUT_MS)
    }

    private fun finalizeSession() {
        mainHandler.removeCallbacks(timeoutRunnable)
        val active = session ?: return
        session = null
        val final = active.latestText?.takeIf { it != active.referenceText }
        val candidates = final?.let {
            CorrectionDetector.detect(active.referenceText, it, active.learnableTokens)
        }.orEmpty()
        val rewritten = final != null && isRewrite(active.inserted, final, candidates.size)
        worker.execute { judgeAndLearn(active, final, candidates, rewritten) }
    }

    /** Worker thread. */
    private fun judgeAndLearn(active: Session, final: String?, candidates: List<Correction>, rewritten: Boolean) {
        var learned = emptyList<Correction>()
        val verdict = when {
            final == null -> "unedited"
            rewritten -> "rewritten"
            candidates.isEmpty() -> "no_candidates"
            else -> {
                val settings = try {
                    Settings.load(active.appContext)
                } catch (_: Exception) {
                    null
                }
                if (settings == null || !settings.isReady()) {
                    "no_judge"
                } else {
                    val decided = try {
                        runBlocking {
                            withTimeoutOrNull(JUDGE_TIMEOUT_MS) {
                                LearningJudge(settings).judge(active.raw, active.inserted, final, candidates)
                            }
                        }
                    } catch (_: Exception) {
                        null
                    }
                    learned = decided.orEmpty()
                    when {
                        decided == null -> "judge_failed"
                        learned.isEmpty() -> "judge_declined"
                        else -> "learned"
                    }
                }
            }
        }
        if (learned.isNotEmpty()) {
            val store = LearnedCorrections(active.appContext)
            learned.forEach { store.learn(it.wrong, it.right) }
            mainHandler.post {
                val listener = feedbackListener
                if (listener != null) {
                    listener(learned)
                } else {
                    Toast.makeText(
                        active.appContext,
                        "Learned: ${learned.joinToString { "${it.wrong} → ${it.right}" }}",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
        DictationHistory(active.appContext).recordOutcome(
            id = active.historyId.value,
            edited = final?.take(MAX_EDITED_CHARS),
            learned = learned,
            verdict = verdict,
        )
    }

    private fun isRewrite(inserted: String, final: String, candidateCount: Int) =
        CorrectionDetector.isRewrite(inserted, final, candidateCount)

    private const val INSERTION_SETTLE_MS = 1_500L
    /** The window stays open this long after the last edit. */
    private const val SESSION_TIMEOUT_MS = 60_000L
    private const val JUDGE_TIMEOUT_MS = 20_000L
    private const val MAX_EDITED_CHARS = 2_000
}
