package edu.gatech.cs8803.roomsense.data.ble

import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.provider.Settings
import edu.gatech.cs8803.roomsense.domain.beacon.SosBeacon
import edu.gatech.cs8803.roomsense.domain.beacon.SosBeaconCodec
import edu.gatech.cs8803.roomsense.ui.RuntimePermissions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class NearbyIncident(
    val code: String,
    val room: String,
    val ssid: String,
    val rssi: Int,
    val lastSeenMillis: Long,
)

class BleIncidentScanner(private val context: Context) {
    private val _incidents = MutableStateFlow<List<NearbyIncident>>(emptyList())
    val incidents: StateFlow<List<NearbyIncident>> = _incidents.asStateFlow()

    private var callback: ScanCallback? = null

    fun start(onFailed: (String) -> Unit = {}): String {
        if (RuntimePermissions.missingForListening(context).isNotEmpty()) {
            return if (Build.VERSION.SDK_INT >= 31) "Nearby devices permission is needed to listen for SOS."
            else "Location permission is needed for Bluetooth scanning."
        }
        if (Build.VERSION.SDK_INT < 31 && locationServicesOff()) {
            return "Turn on system Location. Bluetooth scanning on this Android version needs it."
        }
        val scanner = try {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                ?: return "This device has no Bluetooth radio."
            if (!adapter.isEnabled) return "Turn Bluetooth on to listen for SOS beacons."
            adapter.bluetoothLeScanner ?: return "BLE scanning is not available."
        } catch (_: SecurityException) {
            return "Bluetooth access was denied. Grant Nearby devices permission and retry."
        }
        if (callback != null) return "Listening for SOS beacons."
        val scanCallback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                absorb(result)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                results.forEach(::absorb)
            }

            override fun onScanFailed(errorCode: Int) {
                if (errorCode == SCAN_FAILED_ALREADY_STARTED) return
                callback = null
                val message = scanFailureMessage(errorCode)
                Handler(Looper.getMainLooper()).post { onFailed(message) }
            }
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        return try {
            scanner.startScan(null, settings, scanCallback)
            callback = scanCallback
            "Listening for SOS beacons."
        } catch (error: SecurityException) {
            "Bluetooth scan was denied. ${error.message.orEmpty()}".trim()
        }
    }

    fun stop() {
        val scanCallback = callback ?: return
        callback = null
        try {
            val scanner = context.getSystemService(BluetoothManager::class.java)
                ?.adapter
                ?.bluetoothLeScanner
            scanner?.stopScan(scanCallback)
        } catch (error: SecurityException) {
            // Scan permission was revoked. Nothing further to stop.
        }
    }

    fun prune(now: Long = System.currentTimeMillis(), maxAgeMs: Long = 20_000) {
        _incidents.update { current -> pruneIncidents(current, now, maxAgeMs) }
    }

    private fun absorb(result: ScanResult) {
        val record = result.scanRecord ?: return
        _incidents.update { current ->
            reduceIncidents(
                current = current,
                manufacturer = record.getManufacturerSpecificData(SosBeaconCodec.COMPANY_ID),
                serviceData = record.getServiceData(ParcelUuid(SosBeaconCodec.SERVICE_UUID)),
                rssi = result.rssi,
                now = System.currentTimeMillis(),
            )
        }
    }

    private fun locationServicesOff(): Boolean {
        val manager = context.getSystemService(LocationManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= 28) {
            !manager.isLocationEnabled
        } else {
            @Suppress("DEPRECATION")
            Settings.Secure.getInt(
                context.contentResolver,
                Settings.Secure.LOCATION_MODE,
                Settings.Secure.LOCATION_MODE_OFF,
            ) == Settings.Secure.LOCATION_MODE_OFF
        }
    }

}

internal fun scanFailureMessage(errorCode: Int): String = when (errorCode) {
    ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED -> "This device cannot scan for BLE advertisements."
    ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED -> "BLE scanning could not register. Try listening again."
    ScanCallback.SCAN_FAILED_INTERNAL_ERROR -> "BLE scanning failed inside Android."
    ScanCallback.SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES -> "BLE scanning is out of hardware resources."
    ScanCallback.SCAN_FAILED_SCANNING_TOO_FREQUENTLY -> "BLE scanning was throttled. Wait a moment and try again."
    else -> "BLE scanning failed (code $errorCode)."
}

/**
 * Fold one heard advertisement into the incident list.
 *
 * Android often delivers the legacy advertisement before the scan response is
 * merged. A later packet with an empty SSID must not erase a hotspot name
 * this phone already decoded. A new room name still replaces the old one.
 */
internal fun reduceIncidents(
    current: List<NearbyIncident>,
    manufacturer: ByteArray?,
    serviceData: ByteArray?,
    rssi: Int,
    now: Long,
): List<NearbyIncident> {
    val beacon = SosBeaconCodec.decode(manufacturer, serviceData) ?: return current
    return reduceIncidents(current, beacon, rssi, now)
}

internal fun reduceIncidents(
    current: List<NearbyIncident>,
    beacon: SosBeacon,
    rssi: Int,
    now: Long,
): List<NearbyIncident> {
    if (beacon.code.isBlank()) return current
    val previous = current.firstOrNull { it.code == beacon.code }
    val ssid = beacon.ssid.ifBlank { previous?.ssid.orEmpty() }
    val room = beacon.room.ifBlank { previous?.room.orEmpty() }.ifBlank { "Unknown room" }
    val seen = NearbyIncident(
        code = beacon.code,
        room = room,
        ssid = ssid,
        rssi = rssi,
        lastSeenMillis = now,
    )
    return (current.filter { it.code != seen.code } + seen).sortedByDescending { it.rssi }
}

internal fun pruneIncidents(
    current: List<NearbyIncident>,
    now: Long,
    maxAgeMs: Long = 20_000L,
): List<NearbyIncident> = current.filter { now - it.lastSeenMillis <= maxAgeMs }
