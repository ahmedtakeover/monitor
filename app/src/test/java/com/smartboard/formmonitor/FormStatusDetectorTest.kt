package com.smartboard.formmonitor

import org.junit.Assert.assertEquals
import org.junit.Test

class FormStatusDetectorTest {

    @Test
    fun closedFormRedirectIsClosed() {
        val result = FormStatusDetector.detect(
            "https://docs.google.com/forms/d/e/example/closedform",
            "<div>Attendance is closed now. If you are in a session, ask your instructor.</div>"
        )
        assertEquals("CLOSED", result.status)
    }

    @Test
    fun activeResponseFormIsOpen() {
        val result = FormStatusDetector.detect(
            "https://docs.google.com/forms/d/e/example/viewform",
            "<form action=\"https://docs.google.com/forms/d/e/example/formResponse\"><input name=\"fbzx\" value=\"123\"></form>"
        )
        assertEquals("OPEN", result.status)
    }

    @Test
    fun responseEndpointMentionAloneIsNotOpen() {
        val result = FormStatusDetector.detect(
            "https://docs.google.com/forms/d/e/example/viewform",
            "<html><script>var endpoint='formResponse';</script><body>Loading</body></html>"
        )
        assertEquals("UNKNOWN", result.status)
    }
}
