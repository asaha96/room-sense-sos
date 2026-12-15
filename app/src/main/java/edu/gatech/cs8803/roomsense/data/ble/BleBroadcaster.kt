package edu.gatech.cs8803.roomsense.data.ble

import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import edu.gatech.cs8803.roomsense.domain.beacon.SosBeacon
import edu.gatech.cs8803.roomsense.domain.beacon.SosBeaconCodec

fun interface BleAdvertiseResult {
    fun onResult(started: Boolean, note: String)
}

/**
 * Legacy advertisements, so a second phone on Android 8 or newer can hear them.
 * The incident code and room ride in manufacturer data. The hotspot SSID rides
 * in scan-response service data, because a legacy packet cannot hold both
 * once the SSID is a normal AndroidShare name.
 */
class BleBroadcaster(private val context: Context) {
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private var advertiser: BluetoothLeAdvertiser? = null
    private var callback: AdvertiseCallback? = null

    fun start(beacon: SosBeacon, onResult: BleAdvertiseResult) {
        stop()
        val adapter = try {
            manager?.adapter
        } catch (error: SecurityException) {
            onResult.onResult(false, permissionNote(error))
            return
        }
        if (adapter == null) {
            onResult.onResult(false, "This device has no Bluetooth radio.")
            return
        }
        val enabled = try {
            adapter.isEnabled
        } catch (error: SecurityException) {
            onResult.onResult(false, permissionNote(error))
            return
        }
        if (!enabled) {
            onResult.onResult(false, "Bluetooth is off, so nearby phones cannot hear this SOS yet.")
            return
        }
        if (Build.VERSION.SDK_INT >= 31 && !granted(android.Manifest.permission.BLUETOOTH_ADVERTISE)) {
            onResult.onResult(false, "Bluetooth advertise permission is missing.")
            return
        }
        val le = try {
            adapter.bluetoothLeAdvertiser
        } catch (error: SecurityException) {
            onResult.onResult(false, "BLE advertising was denied. ${error.message.orEmpty()}".trim())
            return
        }
        if (le == null) {
            onResult.onResult(false, "This device cannot send BLE advertisements.")
            return
        }

        val plan = SosBeaconCodec.legacyAdvertisement(beacon)
        if (!plan.fitsLegacyBudget()) {
            onResult.onResult(false, "The BLE packet is too big for a legacy advertisement.")
            return
        }
        advertiser = le

        val advertiseData = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addManufacturerData(SosBeaconCodec.COMPANY_ID, plan.manufacturerData)
            .build()
        val scanResponse = plan.scanResponse?.let { payload ->
            AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .addServiceData(ParcelUuid(SosBeaconCodec.SERVICE_UUID), payload)
                .build()
        }
        val split = plan.scanResponse != null

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .setTimeout(0)
            .build()

        val advertiseCallback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                onResult.onResult(
                    true,
                    if (split) {
                        "Broadcasting over BLE. The hotspot name is in the scan response."
                    } else {
                        "Broadcasting code, room, and hotspot name over BLE."
                    },
                )
            }

            override fun onStartFailure(errorCode: Int) {
                onResult.onResult(false, "BLE advertising failed (code $errorCode).")
            }
        }
        callback = advertiseCallback
        try {
            le.startAdvertising(settings, advertiseData, scanResponse, advertiseCallback)
        } catch (error: SecurityException) {
            callback = null
            advertiser = null
            onResult.onResult(false, "BLE advertising was denied. ${error.message.orEmpty()}".trim())
        } catch (error: IllegalArgumentException) {
            callback = null
            advertiser = null
            onResult.onResult(false, "The BLE packet was rejected. ${error.message.orEmpty()}".trim())
        }
    }

    fun stop() {
        val le = advertiser
        val active = callback
        advertiser = null
        callback = null
        if (le == null || active == null) return
        if (Build.VERSION.SDK_INT >= 31 && !granted(android.Manifest.permission.BLUETOOTH_ADVERTISE)) {
            return
        }
        try {
            le.stopAdvertising(active)
        } catch (error: SecurityException) {
            // Advertise permission was revoked after the broadcast started.
        }
    }

    private fun permissionNote(error: SecurityException): String {
        return "Bluetooth permission is missing. ${error.message.orEmpty()}".trim()
    }

    private fun granted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
}
