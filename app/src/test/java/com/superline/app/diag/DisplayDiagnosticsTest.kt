package com.superline.app.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayDiagnosticsTest {
    private val device = DisplayDiagnostics.Device(
        sdk = 35, release = "15", manufacturer = "Xiaomi", brand = "Redmi", model = "24117RK2CC",
        buildDisplay = "AQ3A.240912.001", incremental = "OS2.0.105.0.VOKCNXM",
    )
    private val focus = DisplayDiagnostics.Focus(
        trusted = false, ownFocus = false, inputs = 40, taken = 12, returned = 11, returnFailed = 1, lent = 5, lendFailed = 0,
    )

    @Test fun carriesTheDeviceAndFocusFacts() {
        val text = DisplayDiagnostics.text(device, focus, "1.0.14")
        assertEquals(
            listOf(
                "virtual display focus",
                "app=1.0.14",
                "sdk=35 android=15",
                "manufacturer=Xiaomi brand=Redmi model=24117RK2CC",
                "build_display=AQ3A.240912.001",
                "incremental=OS2.0.105.0.VOKCNXM",
                "display_trusted=no own_focus=no",
                "actions=40 focus_taken=12 returned=11 return_failed=1",
                "key_focus_given=5 key_focus_failed=0",
            ).joinToString("\n"),
            text,
        )
    }

    @Test fun unknownAndOversizedValuesStayWithinTheLimit() {
        val long = DisplayDiagnostics.Device(34, "", "x".repeat(5_000), "", "m\nodel", "d".repeat(5_000), "i".repeat(5_000))
        val text = DisplayDiagnostics.text(long, DisplayDiagnostics.Focus(null, null, 1, 0, 0, 0, 0, 0), "1.0.14")
        assertTrue(text.length <= DisplayDiagnostics.LIMIT)
        assertTrue("android=unknown" in text)
        assertTrue("model=m odel" in text)
        assertTrue("display_trusted=unknown own_focus=unknown" in text)
    }
}
