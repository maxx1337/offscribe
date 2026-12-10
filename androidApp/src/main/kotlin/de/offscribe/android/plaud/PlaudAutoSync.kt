package de.offscribe.android.plaud

import android.annotation.SuppressLint
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import android.bluetooth.le.ScanFilter
import android.content.Context
import android.os.Build
import de.offscribe.core.plaud.AutoSyncRecorder
import de.offscribe.core.plaud.PlaudAdvertisement

/**
 * "Automatisch übertragen" on Android (E-025): the recorder is a companion device (`CompanionDeviceManager`). Android
 * watches for it with its own Bluetooth scan and starts [PlaudPresenceService] when it comes into range, also with the
 * app closed. The association is also what allows the transfer service to start from the background
 * (`REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND`). Nothing is sent to the recorder for this; the
 * connection afterwards uses the same read-only commands as a tap on "Verbinden".
 */
class PlaudAutoSyncSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("plaud-auto-sync", Context.MODE_PRIVATE)

    /** The recorder to connect to on its own; null when automatic transfer is off. */
    var recorder: AutoSyncRecorder?
        get() = AutoSyncRecorder.decode(prefs.getString(KEY, null))
        set(value) {
            prefs.edit().apply { if (value == null) remove(KEY) else putString(KEY, value.encode()) }.apply()
        }

    private companion object {
        const val KEY = "recorder"
    }
}

/** The companion-device calls; all need only the recorder's Bluetooth address. */
object PlaudCompanion {
    private fun manager(context: Context): CompanionDeviceManager? = context.getSystemService(CompanionDeviceManager::class.java)

    /**
     * For the system dialog: exactly this recorder, found by its serial in the advertisement (company 0x005D, serial at
     * bytes 9..16 after the company ID, [PA]/[OP] in docs/plaud-protokoll.md). Not by address: whether the recorder
     * uses a public address is unconfirmed.
     */
    fun request(serial: String): AssociationRequest {
        val data = ByteArray(SERIAL_OFFSET + 8)
        val mask = ByteArray(SERIAL_OFFSET + 8)
        for (i in 0 until 8) {
            data[SERIAL_OFFSET + i] = serial.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            mask[SERIAL_OFFSET + i] = 0xFF.toByte()
        }
        val filter = BluetoothLeDeviceFilter.Builder()
            .setScanFilter(ScanFilter.Builder().setManufacturerData(PlaudAdvertisement.COMPANY_ID, data, mask).build())
            .build()
        return AssociationRequest.Builder().addDeviceFilter(filter).setSingleDevice(true).build()
    }

    /** Serial position in the manufacturer data as Android reports it (without the two company-ID bytes). */
    private const val SERIAL_OFFSET = 9

    @Suppress("DEPRECATION") // getAssociations: the replacement needs API 33, minSdk is 31.
    fun isAssociated(context: Context, address: String): Boolean {
        val manager = manager(context) ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            manager.myAssociations.any { it.deviceMacAddress?.toString().equals(address, ignoreCase = true) }
        } else {
            manager.associations.any { it.equals(address, ignoreCase = true) }
        }
    }

    /** Asks Android to start [PlaudPresenceService] whenever the recorder comes into range. */
    @SuppressLint("MissingPermission") // REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE is a normal permission (manifest).
    @Suppress("DEPRECATION") // The request-based variant needs API 36.
    fun startObserving(context: Context, address: String) {
        manager(context)?.startObservingDevicePresence(address)
    }

    /** Automatic transfer switched off: stop watching and drop the association. */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun forget(context: Context, address: String) {
        val manager = manager(context) ?: return
        runCatching { manager.stopObservingDevicePresence(address) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            manager.myAssociations.filter { it.deviceMacAddress?.toString().equals(address, ignoreCase = true) }
                .forEach { runCatching { manager.disassociate(it.id) } }
        } else {
            runCatching { manager.disassociate(address) }
        }
    }
}

/**
 * Started by Android when the associated recorder comes into range (or bound while it is). Hands over to
 * [PlaudController.recorderNearby]; the controller starts [PlaudTransferService] itself, which keeps the process alive
 * while connected. Android may call several of the methods below for one event; the controller ignores repeats.
 */
class PlaudPresenceService : CompanionDeviceService() {
    // API 36: the new callback. Older versions call the ones below.
    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        if (event.event == DevicePresenceEvent.EVENT_BLE_APPEARED || event.event == DevicePresenceEvent.EVENT_BT_CONNECTED) nearby()
    }

    // API 33-35.
    override fun onDeviceAppeared(associationInfo: AssociationInfo) = nearby()

    // API 31-32.
    @Deprecated("Replaced in API 33")
    override fun onDeviceAppeared(address: String) = nearby()

    private fun nearby() {
        PlaudController.get(this).recorderNearby()
    }
}
