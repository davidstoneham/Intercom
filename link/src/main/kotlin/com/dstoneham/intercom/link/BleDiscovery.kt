package com.dstoneham.intercom.link

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import java.util.UUID

class ScanHit(val device: BluetoothDevice, val serviceData: ByteArray)

/**
 * BLE advertising + filtered scanning. The service UUID goes in the advertisement and the
 * service data (tag/ID + PSM, 10 bytes) in the scan response, which keeps both under 31 bytes.
 * Normal mode uses [SERVICE_UUID]; pairing mode uses [PAIRING_UUID] so the two never mix.
 */
@SuppressLint("MissingPermission")
class BleDiscovery(context: Context) {
    private val adapter: BluetoothAdapter? =
        (context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private var advertiseCallback: AdvertiseCallback? = null
    private var scanCallback: ScanCallback? = null

    @Synchronized
    fun startAdvertising(uuid: UUID, serviceData: ByteArray, lowPower: Boolean) {
        stopAdvertising()
        val advertiser = adapter?.bluetoothLeAdvertiser ?: return
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(
                if (lowPower) AdvertiseSettings.ADVERTISE_MODE_LOW_POWER
                else AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY,
            )
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceUuid(ParcelUuid(uuid))
            .build()
        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceData(ParcelUuid(uuid), serviceData)
            .build()
        val cb = object : AdvertiseCallback() {}
        advertiseCallback = cb
        advertiser.startAdvertising(settings, data, scanResponse, cb)
    }

    @Synchronized
    fun stopAdvertising() {
        val cb = advertiseCallback ?: return
        advertiseCallback = null
        try {
            adapter?.bluetoothLeAdvertiser?.stopAdvertising(cb)
        } catch (e: IllegalStateException) {
            // Bluetooth turned off
        }
    }

    @Synchronized
    fun startScan(uuid: UUID, lowPower: Boolean = true, onHit: (ScanHit) -> Unit) {
        stopScan()
        val scanner = adapter?.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(uuid)).build()
        val settings = ScanSettings.Builder()
            .setScanMode(
                if (lowPower) ScanSettings.SCAN_MODE_LOW_POWER else ScanSettings.SCAN_MODE_LOW_LATENCY,
            )
            .build()
        val parcel = ParcelUuid(uuid)
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val data = result.scanRecord?.getServiceData(parcel) ?: return
                onHit(ScanHit(result.device, data))
            }
        }
        scanCallback = cb
        scanner.startScan(listOf(filter), settings, cb)
    }

    @Synchronized
    fun stopScan() {
        val cb = scanCallback ?: return
        scanCallback = null
        try {
            adapter?.bluetoothLeScanner?.stopScan(cb)
        } catch (e: IllegalStateException) {
            // Bluetooth turned off
        }
    }

    fun stopAll() {
        stopAdvertising()
        stopScan()
    }

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("7a1c0e5e-3f64-4b7e-9c52-1d0c1a7e0001")
        val PAIRING_UUID: UUID = UUID.fromString("7a1c0e5e-3f64-4b7e-9c52-1d0c1a7e0002")
    }
}
