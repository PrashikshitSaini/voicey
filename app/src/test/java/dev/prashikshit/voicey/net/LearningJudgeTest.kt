package dev.prashikshit.voicey.net

import dev.prashikshit.voicey.data.Correction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LearningJudgeTest {
    private val candidates = listOf(Correction("Grok", "Groq"), Correction("meeting", "call"))

    @Test fun keepsOnlyApprovedCandidates() {
        val reply = """{"learn":[{"wrong":"grok","right":"Groq"}]}"""
        assertEquals(listOf(Correction("Grok", "Groq")), LearningJudge.parseDecisions(reply, candidates))
    }

    @Test fun rejectsInventedPairsAndToleratesSurroundingText() {
        val reply = "Sure:\n{\"learn\":[{\"wrong\":\"Voice e\",\"right\":\"Voicey\"}]}\nDone"
        assertTrue(LearningJudge.parseDecisions(reply, candidates).isEmpty())
    }

    @Test fun malformedOrEmptyRepliesLearnNothing() {
        assertTrue(LearningJudge.parseDecisions("no json", candidates).isEmpty())
        assertTrue(LearningJudge.parseDecisions("""{"learn":[]}""", candidates).isEmpty())
        assertTrue(LearningJudge.parseDecisions("""{"learn":"Grok"}""", candidates).isEmpty())
    }
}
