package edu.gatech.cs8803.roomsense.ui

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Test

class RuntimePermissionsTest {
    @Test
    fun android12ListeningNeedsScanAndConnect() {
        assertEquals(
            listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
            ),
            RuntimePermissions.requiredForListening(31),
        )
    }

    @Test
    fun olderListeningNeedsFineLocation() {
        assertEquals(
            listOf(Manifest.permission.ACCESS_FINE_LOCATION),
            RuntimePermissions.requiredForListening(26),
        )
        assertEquals(
            listOf(Manifest.permission.ACCESS_FINE_LOCATION),
            RuntimePermissions.requiredForListening(30),
        )
    }
}
