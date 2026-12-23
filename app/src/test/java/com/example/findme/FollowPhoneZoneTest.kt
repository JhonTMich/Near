package com.example.findme

import com.example.findme.widget.WidgetStore
import org.junit.Assert.*
import org.junit.Test

/** After a trip the profile's zone must move to the phone's, also from the background sync. */
class FollowPhoneZoneTest {
    @Test fun profileFollowsThePhoneAfterATrip() {
        assertEquals("Europe/Madrid", WidgetStore.zoneToFollow("America/Lima", "Europe/Madrid", null))
    }

    @Test fun nothingChangesWhileTheyMatch() {
        assertNull(WidgetStore.zoneToFollow("America/Lima", "America/Lima", null))
    }

    @Test fun aZoneTheServerRefusedIsNotSentAgain() {
        assertNull(WidgetStore.zoneToFollow("America/Lima", "Mars/Olympus", "Mars/Olympus"))
        assertEquals("Europe/Madrid", WidgetStore.zoneToFollow("America/Lima", "Europe/Madrid", "Mars/Olympus"))
    }

    @Test fun anEmptyPhoneZoneIsIgnored() {
        assertNull(WidgetStore.zoneToFollow("America/Lima", "", null))
    }
}
