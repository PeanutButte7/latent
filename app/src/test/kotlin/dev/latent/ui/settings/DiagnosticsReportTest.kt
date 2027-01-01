package dev.latent.ui.settings

import dev.latent.diag.DiagnosticsLog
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
            Latent diagnostics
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
    fun `Bluetooth addresses are cut to their end`() {
        val text = report("09:00:00.000 [ble] Found 04:C4:61:0a:1B:2C \"X100V\", then 04:C4:61:0A:1B:2D")
        assertTrue(text.endsWith("09:00:00.000 [ble] Found xx:xx:xx:xx:1B:2C \"X100V\", then xx:xx:xx:xx:1B:2D\n"))
    }

    @Test
    fun `an empty log says so`() {
        assertTrue(report(DiagnosticsLog().dump()).endsWith("\n\nThe log is empty.\n"))
    }
}
