package dev.rangefinder.ui.settings

import dev.rangefinder.diag.DiagnosticsLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class DiagnosticsReportTest {
    private fun report(log: String) = diagnosticsReport(
        log = log,
        created = LocalDateTime.of(2026, 12, 24, 9, 5, 7),
        appVersion = "0.1 (1)",
        androidVersion = "16 (API 36)",
        phoneModel = "Google Pixel 9",
    )

    @Test
    fun `header names app, Android and phone, and the log follows`() {
        val expected = """
            Rangefinder diagnostics
            Created: 2026-12-24 09:05:07
            App: 0.1 (1)
            Android: 16 (API 36)
            Phone: Google Pixel 9

            09:00:00.000 [ble] connected
            09:00:01.000 [wifi] joined

        """.trimIndent()
        assertEquals(expected, report("09:00:00.000 [ble] connected\n09:00:01.000 [wifi] joined"))
    }

    @Test
    fun `an empty log says so`() {
        assertTrue(report(DiagnosticsLog().dump()).endsWith("\n\nThe log is empty.\n"))
    }
}
