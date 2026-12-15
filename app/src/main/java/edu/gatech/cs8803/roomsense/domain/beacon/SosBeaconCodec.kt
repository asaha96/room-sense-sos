package edu.gatech.cs8803.roomsense.domain.beacon

import java.io.ByteArrayOutputStream
import java.util.UUID

data class SosBeacon(
    val code: String,
    val ssid: String,
    val room: String,
)

/**
 * Manufacturer payload, and the scan-response payload when the SSID had to move.
 * [scanResponse] is null when version 1 already fits in the legacy advertisement.
 */
class LegacyAdvertisement(
    val manufacturerData: ByteArray,
    val scanResponse: ByteArray?,
) {
    fun fitsLegacyBudget(): Boolean {
        val advert = SosBeaconCodec.FLAGS_FIELD_BYTES +
            SosBeaconCodec.AD_FIELD_OVERHEAD +
            SosBeaconCodec.COMPANY_ID_BYTES +
            manufacturerData.size
        if (advert > SosBeaconCodec.LEGACY_PACKET_BYTES) return false
        val response = scanResponse ?: return true
        val scan = SosBeaconCodec.AD_FIELD_OVERHEAD +
            SosBeaconCodec.UUID_16_BYTES +
            response.size
        return scan <= SosBeaconCodec.LEGACY_PACKET_BYTES
    }
}

/**
 * Compact beacon used as BLE manufacturer data, with the hotspot name split
 * into service data when the legacy 31-byte advertisement cannot hold it.
 *
 * Layout: magic "RS", version byte, then length-prefixed UTF-8 fields.
 * Version 1 is code + ssid + room. Version 2 is code + room. Version 3 is ssid.
 *
 * [COMPANY_ID] and [SERVICE_UUID] are prototype identifiers for this class
 * project. They are not registered with the Bluetooth SIG.
 */
object SosBeaconCodec {
    const val COMPANY_ID: Int = 0x5243
    val SERVICE_UUID: UUID = UUID.fromString("00005243-0000-1000-8000-00805f9b34fb")

    const val VERSION_FULL: Int = 1
    const val VERSION_ROOM: Int = 2
    const val VERSION_SSID: Int = 3

    /** Legacy advertising and scan-response PDUs each hold 31 bytes of AD structures. */
    const val LEGACY_PACKET_BYTES: Int = 31

    /**
     * Flags field some stacks still attach. Reserving it keeps a non-connectable
     * advertisement inside the legacy packet when that happens.
     */
    const val FLAGS_FIELD_BYTES: Int = 3
    const val AD_FIELD_OVERHEAD: Int = 2
    const val COMPANY_ID_BYTES: Int = 2
    const val UUID_16_BYTES: Int = 2

    /** Manufacturer payload after flags, the AD header, and the company id. */
    const val MANUFACTURER_PAYLOAD_MAX: Int =
        LEGACY_PACKET_BYTES - FLAGS_FIELD_BYTES - AD_FIELD_OVERHEAD - COMPANY_ID_BYTES

    /** Service-data payload after the AD header and a 16-bit UUID. Scan responses omit flags. */
    const val SERVICE_PAYLOAD_MAX: Int =
        LEGACY_PACKET_BYTES - AD_FIELD_OVERHEAD - UUID_16_BYTES

    private const val MAGIC_0: Byte = 'R'.code.toByte()
    private const val MAGIC_1: Byte = 'S'.code.toByte()

    fun encodeFull(code: String, ssid: String, room: String, maxBytes: Int = 180): ByteArray {
        return fit(maxBytes) { roomName, ssidName ->
            frame(VERSION_FULL, listOf(code, ssidName, roomName))
        }.invoke(room, ssid)
    }

    fun encodeRoom(code: String, room: String, maxBytes: Int = MANUFACTURER_PAYLOAD_MAX): ByteArray {
        var roomName = room
        var encoded = frame(VERSION_ROOM, listOf(code, roomName))
        while (encoded.size > maxBytes && roomName.isNotEmpty()) {
            roomName = shorten(roomName)
            encoded = frame(VERSION_ROOM, listOf(code, roomName))
        }
        return encoded
    }

    fun encodeSsid(ssid: String, maxBytes: Int = SERVICE_PAYLOAD_MAX): ByteArray {
        var name = ssid
        var encoded = frame(VERSION_SSID, listOf(name))
        while (encoded.size > maxBytes && name.isNotEmpty()) {
            name = shorten(name)
            encoded = frame(VERSION_SSID, listOf(name))
        }
        return encoded
    }

    /**
     * Bytes that go on the air: manufacturer data, plus service data when the
     * code, room, and SSID do not fit together in one legacy advertisement.
     */
    fun legacyAdvertisement(beacon: SosBeacon): LegacyAdvertisement {
        val full = encodeFull(
            beacon.code,
            beacon.ssid,
            beacon.room,
            maxBytes = MANUFACTURER_PAYLOAD_MAX,
        )
        val decoded = decode(full, null)
        val intact = decoded != null &&
            decoded.code == beacon.code &&
            decoded.ssid == beacon.ssid &&
            decoded.room == beacon.room &&
            full.size <= MANUFACTURER_PAYLOAD_MAX
        if (intact) return LegacyAdvertisement(full, null)
        return LegacyAdvertisement(
            manufacturerData = encodeRoom(beacon.code, beacon.room, maxBytes = MANUFACTURER_PAYLOAD_MAX),
            scanResponse = encodeSsid(beacon.ssid, maxBytes = SERVICE_PAYLOAD_MAX),
        )
    }

    fun decode(manufacturer: ByteArray?, serviceData: ByteArray?): SosBeacon? {
        val primary = manufacturer?.let(::parse) ?: return null
        return when (primary.version) {
            VERSION_FULL -> {
                if (primary.parts.size < 3) return null
                SosBeacon(primary.parts[0], primary.parts[1], primary.parts[2])
            }
            VERSION_ROOM -> {
                if (primary.parts.size < 2) return null
                val ssid = serviceData?.let(::parse)
                    ?.takeIf { it.version == VERSION_SSID }
                    ?.parts
                    ?.firstOrNull()
                    .orEmpty()
                SosBeacon(primary.parts[0], ssid, primary.parts[1])
            }
            else -> null
        }
    }

    private fun fit(
        maxBytes: Int,
        encode: (roomName: String, ssidName: String) -> ByteArray,
    ): (String, String) -> ByteArray = { room, ssid ->
        var roomName = room
        var ssidName = ssid
        var encoded = encode(roomName, ssidName)
        while (encoded.size > maxBytes && roomName.isNotEmpty()) {
            roomName = shorten(roomName)
            encoded = encode(roomName, ssidName)
        }
        while (encoded.size > maxBytes && ssidName.isNotEmpty()) {
            ssidName = shorten(ssidName)
            encoded = encode(roomName, ssidName)
        }
        encoded
    }

    /** Drop one Unicode scalar, never a single half of a surrogate pair. */
    private fun shorten(value: String): String {
        if (value.isEmpty()) return value
        val last = value.last()
        if (last.isLowSurrogate() && value.length >= 2 && value[value.length - 2].isHighSurrogate()) {
            return value.dropLast(2)
        }
        return value.dropLast(1)
    }

    private fun frame(version: Int, parts: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(MAGIC_0.toInt())
        out.write(MAGIC_1.toInt())
        out.write(version)
        for (part in parts) {
            val bytes = utf8Within(part, 255)
            out.write(bytes.size)
            out.write(bytes)
        }
        return out.toByteArray()
    }

    private fun utf8Within(text: String, maxBytes: Int): ByteArray {
        var value = text
        var bytes = value.toByteArray(Charsets.UTF_8)
        while (bytes.size > maxBytes && value.isNotEmpty()) {
            value = shorten(value)
            bytes = value.toByteArray(Charsets.UTF_8)
        }
        return bytes
    }

    private data class Parsed(val version: Int, val parts: List<String>)

    private fun parse(bytes: ByteArray): Parsed? {
        if (bytes.size < 3) return null
        if (bytes[0] != MAGIC_0 || bytes[1] != MAGIC_1) return null
        val version = bytes[2].toInt() and 0xFF
        val parts = mutableListOf<String>()
        var index = 3
        while (index < bytes.size) {
            val length = bytes[index].toInt() and 0xFF
            index += 1
            if (index + length > bytes.size) return null
            parts += String(bytes, index, length, Charsets.UTF_8)
            index += length
        }
        return Parsed(version, parts)
    }
}
