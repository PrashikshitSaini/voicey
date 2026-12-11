package dev.prashikshit.voicey.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LearningRewriteTest {
    @Test fun fixingOneWordIsNotARewrite() {
        assertFalse(CorrectionDetector.isRewrite("ask grok about the launch", "ask Groq about the launch", 1))
    }

    @Test fun typingMoreAfterTheDictationIsNotARewrite() {
        assertFalse(CorrectionDetector.isRewrite("see you at five", "see you at five, bring the deck too", 0))
    }

    @Test fun replacingMostOfTheSentenceIsARewrite() {
        assertTrue(CorrectionDetector.isRewrite("send the report to the team tomorrow", "I'll call you later tonight", 2))
    }

    @Test fun manySeparateReplacementsIsARewrite() {
        assertTrue(CorrectionDetector.isRewrite("a b c d e f g h", "a b c d e f g h", 4))
    }
}
