package edu.gatech.cs8803.roomsense.domain.beacon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SosBeaconCodecTest {
    @Test
    fun fullPacketRoundTrips() {
        val packet = SosBeaconCodec.encodeFull("K7NP4Q", "ROOMSENSE-SOS", "Studio")
        assertEquals(
            SosBeacon("K7NP4Q", "ROOMSENSE-SOS", "Studio"),
            SosBeaconCodec.decode(packet, null),
        )
    }

    @Test
    fun unicodeRoomRoundTrips() {
        val packet = SosBeaconCodec.encodeFull("ABCDEF", "Hall", "Café")
        assertEquals(SosBeacon("ABCDEF", "Hall", "Café"), SosBeaconCodec.decode(packet, null))
    }

    @Test
    fun legacySplitCarriesSsidInServiceData() {
        val room = SosBeaconCodec.encodeRoom("ABCDEF", "A very long room name that will not fit", maxBytes = 24)
        val ssid = SosBeaconCodec.encodeSsid("AndroidShare_1234")
        assertTrue(room.size <= 24)
        val decoded = SosBeaconCodec.decode(room, ssid)
        assertEquals("ABCDEF", decoded?.code)
        assertEquals("AndroidShare_1234", decoded?.ssid)
        assertTrue(decoded!!.room.isNotEmpty())
        assertTrue(decoded.room.length < "A very long room name that will not fit".length)
    }

    @Test
    fun garbageAndEmptyAreIgnored() {
        assertNull(SosBeaconCodec.decode(null, null))
        assertNull(SosBeaconCodec.decode(byteArrayOf(1, 2, 3, 4), null))
        assertNull(SosBeaconCodec.decode(byteArrayOf('R'.code.toByte(), 'S'.code.toByte(), 9), null))
        assertNull(SosBeaconCodec.decode(truncatedFrame(), null))
        assertNull(SosBeaconCodec.decode(SosBeaconCodec.encodeSsid("AndroidShare_1234"), null))
    }

    @Test
    fun androidShareNameMovesToTheScanResponseAndRoundTrips() {
        val beacon = SosBeacon("GHFMK9", "AndroidShare_8063", "Studio")
        val plan = SosBeaconCodec.legacyAdvertisement(beacon)
        assertTrue(plan.scanResponse != null)
        assertTrue(plan.fitsLegacyBudget())
        assertEquals(beacon, SosBeaconCodec.decode(plan.manufacturerData, plan.scanResponse))
        assertTrue(plan.manufacturerData.size <= SosBeaconCodec.MANUFACTURER_PAYLOAD_MAX)
        assertTrue(plan.scanResponse!!.size <= SosBeaconCodec.SERVICE_PAYLOAD_MAX)
    }

    @Test
    fun shortBeaconStaysInOnePacket() {
        val beacon = SosBeacon("GHFMK9", "Hall", "Studio")
        val plan = SosBeaconCodec.legacyAdvertisement(beacon)
        assertNull(plan.scanResponse)
        assertTrue(plan.fitsLegacyBudget())
        assertEquals(beacon, SosBeaconCodec.decode(plan.manufacturerData, null))
    }

    @Test
    fun longRoomIsCutOnACodePointBoundaryAndKeepsTheSsid() {
        val room = "Lab " + "\uD83D\uDE00".repeat(8)
        val beacon = SosBeacon("ABCDEF", "AndroidShare_1234", room)
        val plan = SosBeaconCodec.legacyAdvertisement(beacon)
        assertTrue(plan.fitsLegacyBudget())
        val heard = SosBeaconCodec.decode(plan.manufacturerData, plan.scanResponse)
        assertEquals("ABCDEF", heard?.code)
        assertEquals("AndroidShare_1234", heard?.ssid)
        assertTrue(room.startsWith(heard!!.room))
        assertTrue(heard.room.length < room.length)
        assertTrue(!heard.room.contains('\uFFFD'))
    }

    @Test
    fun longSsidIsTruncatedInsideTheScanResponseBudget() {
        val ssid = "AndroidShare_" + "X".repeat(40)
        val plan = SosBeaconCodec.legacyAdvertisement(SosBeacon("ABCDEF", ssid, "Studio"))
        assertTrue(plan.scanResponse != null)
        assertTrue(plan.scanResponse!!.size <= SosBeaconCodec.SERVICE_PAYLOAD_MAX)
        assertTrue(plan.fitsLegacyBudget())
        val heard = SosBeaconCodec.decode(plan.manufacturerData, plan.scanResponse)!!
        assertEquals("ABCDEF", heard.code)
        assertEquals("Studio", heard.room)
        assertTrue(ssid.startsWith(heard.ssid))
        assertTrue(heard.ssid.length < ssid.length)
        assertTrue(heard.ssid.isNotEmpty())
    }

    @Test
    fun missingSsidRoundTripsAsEmpty() {
        val beacon = SosBeacon("ABCDEF", "", "Studio")
        val plan = SosBeaconCodec.legacyAdvertisement(beacon)
        assertEquals(beacon, SosBeaconCodec.decode(plan.manufacturerData, plan.scanResponse))
    }

    @Test
    fun nonAsciiSsidRoundTripsWhenItFitsTheScanResponse() {
        val beacon = SosBeacon("ABCDEF", "Café-Wing", "Studio")
        val heard = SosBeaconCodec.decode(
            SosBeaconCodec.legacyAdvertisement(beacon).manufacturerData,
            SosBeaconCodec.legacyAdvertisement(beacon).scanResponse,
        )
        assertEquals(beacon, heard)
    }

    @Test
    fun serviceDataIsIgnoredUnlessItIsTheSsidVersion() {
        val room = SosBeaconCodec.encodeRoom("ABCDEF", "Studio")
        val wrong = SosBeaconCodec.encodeFull("ABCDEF", "Hall", "Studio")
        assertEquals(
            SosBeacon("ABCDEF", "", "Studio"),
            SosBeaconCodec.decode(room, wrong),
        )
    }

    private fun truncatedFrame(): ByteArray {
        val packet = SosBeaconCodec.encodeRoom("ABCDEF", "Studio")
        return packet.copyOf(packet.size - 1)
    }
}
