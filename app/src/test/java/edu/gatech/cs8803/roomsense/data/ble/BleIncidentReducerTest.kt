package edu.gatech.cs8803.roomsense.data.ble

import edu.gatech.cs8803.roomsense.domain.beacon.SosBeacon
import edu.gatech.cs8803.roomsense.domain.beacon.SosBeaconCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BleIncidentReducerTest {
    @Test
    fun advertisementThenScanResponseShowsCodeRoomAndSsid() {
        val beacon = SosBeacon("GHFMK9", "AndroidShare_8063", "Studio")
        val plan = SosBeaconCodec.legacyAdvertisement(beacon)
        val afterAdvert = reduceIncidents(
            current = emptyList(),
            manufacturer = plan.manufacturerData,
            serviceData = null,
            rssi = -70,
            now = 1_000L,
        )
        assertEquals("GHFMK9", afterAdvert.single().code)
        assertEquals("Studio", afterAdvert.single().room)
        assertEquals("", afterAdvert.single().ssid)

        val afterScan = reduceIncidents(
            current = afterAdvert,
            manufacturer = plan.manufacturerData,
            serviceData = plan.scanResponse,
            rssi = -62,
            now = 1_200L,
        )
        assertEquals(beacon.ssid, afterScan.single().ssid)
        assertEquals("Studio", afterScan.single().room)
        assertEquals(-62, afterScan.single().rssi)
    }

    @Test
    fun laterAdvertisementWithoutScanResponseKeepsTheHotspotName() {
        val first = incident(ssid = "AndroidShare_8063", room = "Studio", rssi = -60, seen = 1_000L)
        val roomOnly = SosBeaconCodec.encodeRoom("GHFMK9", "Office")
        val next = reduceIncidents(
            current = listOf(first),
            manufacturer = roomOnly,
            serviceData = null,
            rssi = -55,
            now = 2_000L,
        )
        assertEquals("Office", next.single().room)
        assertEquals("AndroidShare_8063", next.single().ssid)
        assertEquals(-55, next.single().rssi)
    }

    @Test
    fun roomChangeWithScanResponseUpdatesBothFields() {
        val plan = SosBeaconCodec.legacyAdvertisement(
            SosBeacon("GHFMK9", "AndroidShare_8063", "Office"),
        )
        val next = reduceIncidents(
            current = listOf(incident(ssid = "AndroidShare_8063", room = "Studio", rssi = -60, seen = 1_000L)),
            manufacturer = plan.manufacturerData,
            serviceData = plan.scanResponse,
            rssi = -50,
            now = 3_000L,
        )
        assertEquals("Office", next.single().room)
        assertEquals("AndroidShare_8063", next.single().ssid)
    }

    @Test
    fun blankCodeAndGarbageAreIgnored() {
        val kept = listOf(incident(ssid = "Hall", room = "Studio", rssi = -40, seen = 5L))
        assertEquals(kept, reduceIncidents(kept, SosBeacon("", "Hall", "Studio"), rssi = -20, now = 6L))
        assertEquals(kept, reduceIncidents(kept, manufacturer = byteArrayOf(1, 2, 3), serviceData = null, rssi = -20, now = 6L))
    }

    @Test
    fun strongerSignalSortsFirst() {
        val weaker = incident(code = "AAAAAA", rssi = -80, seen = 1L)
        val stronger = incident(code = "BBBBBB", rssi = -40, seen = 1L)
        val sorted = reduceIncidents(listOf(weaker), stronger.toBeacon(), rssi = -40, now = 2L)
        assertEquals(listOf("BBBBBB", "AAAAAA"), sorted.map { it.code })
    }

    @Test
    fun pruneKeepsTheTwentySecondBoundaryAndDropsOlder() {
        val fresh = incident(seen = 20_000L)
        val edge = incident(code = "EDGE00", seen = 0L)
        assertEquals(listOf(fresh, edge), pruneIncidents(listOf(fresh, edge), now = 20_000L))
        assertTrue(pruneIncidents(listOf(edge), now = 20_001L).isEmpty())
    }

    private fun incident(
        code: String = "GHFMK9",
        ssid: String = "AndroidShare_8063",
        room: String = "Studio",
        rssi: Int = -60,
        seen: Long = 1_000L,
    ) = NearbyIncident(code, room, ssid, rssi, seen)

    private fun NearbyIncident.toBeacon() = SosBeacon(code, ssid, room)
}
