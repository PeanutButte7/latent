package dev.rangefinder.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

class PermissionsTest {
    @Test
    fun `refusing twice is final`() {
        val first = refusalAfterRequest(before = null, canExplain = true)
        assertEquals(Refusal.AskAgain, first)
        assertEquals(Refusal.Final, refusalAfterRequest(first, canExplain = false))
    }

    @Test
    fun `closing the first dialog without an answer is not final`() {
        assertEquals(Refusal.AskAgain, refusalAfterRequest(before = null, canExplain = false))
    }

    @Test
    fun `the system asking again undoes a final refusal`() {
        assertEquals(Refusal.AskAgain, refusalAfterRequest(Refusal.Final, canExplain = true))
    }
}
