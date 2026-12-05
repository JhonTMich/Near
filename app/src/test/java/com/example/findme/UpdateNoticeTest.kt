package com.example.findme

import com.example.findme.data.repository.AppRelease
import com.example.findme.data.repository.ReleaseApk
import com.example.findme.util.UpdateNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateNoticeTest {
    private fun release(version: String, notes: String = "") =
        AppRelease(version, ReleaseApk("Near-$version.apk", "https://github.com/JhonTMich/Near/releases/download/x", 1, "0".repeat(64)), notes)

    @Test fun notifiesEachNewVersionOnce() {
        assertTrue(UpdateNotice.shouldNotify(release("v1.10"), null))
        assertTrue(UpdateNotice.shouldNotify(release("v1.11"), "v1.10"))
        assertFalse(UpdateNotice.shouldNotify(release("v1.10"), "v1.10"))
        assertFalse(UpdateNotice.shouldNotify(release("v1.10"), "1.10.0"))
        assertFalse(UpdateNotice.shouldNotify(null, null))
    }

    @Test fun textShowsTheVersionAndTheFirstNote() {
        assertEquals("Near 1.10 está disponible" to "Recordatorios por tipo de actividad",
            UpdateNotice.text(release("v1.10", "\n- Recordatorios por tipo de actividad\n- Otra cosa")))
        assertEquals("Toca para descargarla e instalarla.", UpdateNotice.text(release("v1.10")).second)
    }
}
