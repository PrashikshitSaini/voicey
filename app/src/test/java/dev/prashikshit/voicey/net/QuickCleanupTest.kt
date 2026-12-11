package dev.prashikshit.voicey.net

import dev.prashikshit.voicey.data.Correction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickCleanupTest {
    @Test fun shortMeansOneToEightWords() {
        assertTrue(QuickCleanup.isShort("ok see you at five"))
        assertFalse(QuickCleanup.isShort("this is a much longer message with more than eight words"))
        assertFalse(QuickCleanup.isShort("   "))
    }

    @Test fun removesFillersAndCapitalizes() {
        assertEquals("Okay see you at five.", QuickCleanup.clean("um, okay uh see you at five.", emptyList(), ""))
    }

    @Test fun keepsWordsThatContainFillerLetters() {
        assertEquals("Ahmed is here", QuickCleanup.clean("ahmed is here", emptyList(), ""))
        assertEquals("Summer plans", QuickCleanup.clean("summer plans", emptyList(), ""))
    }

    @Test fun appliesLearnedCorrectionsAsWholeWords() {
        val corrections = listOf(Correction("cloud", "Claude"))
        assertEquals("Ask Claude about cloudy days", QuickCleanup.clean("ask cloud about cloudy days", corrections, ""))
    }

    @Test fun neverAppliesNumberOrTinyWordCorrectionsLocally() {
        val corrections = listOf(Correction("30", "20"), Correction("T", "TUI"), Correction("UI", "TUI"))
        assertEquals("Meet at 30 with the UI team", QuickCleanup.clean("meet at 30 with the UI team", corrections, ""))
    }

    @Test fun continuesAnOpenSentenceInLowercase() {
        assertEquals("and the deck", QuickCleanup.clean("and the deck", emptyList(), "Bring the notes"))
        assertEquals("And the deck", QuickCleanup.clean("and the deck", emptyList(), "Bring the notes."))
    }
}
