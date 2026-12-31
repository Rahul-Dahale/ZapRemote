package com.tvremote

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.*
import android.content.Intent
import android.provider.Settings
import java.util.concurrent.Executors

/** The phone acts as a Bluetooth keyboard and media remote (HID device). */
@SuppressLint("MissingPermission")
class BtLink(private val act: Activity, private val status: (String) -> Unit) : Link {
    private val adapter = act.getSystemService(BluetoothManager::class.java).adapter
    private var hid: BluetoothHidDevice? = null
    private var tv: BluetoothDevice? = null
    private var dialog: AlertDialog? = null
    private var registered = false
    private var closed = false
    private val io = Executors.newSingleThreadExecutor()

    // Report 1 = keyboard, report 2 = consumer control
    private val descriptor = intArrayOf(
        0x05,0x01,0x09,0x06,0xA1,0x01,0x85,0x01,0x05,0x07,0x19,0xE0,0x29,0xE7,0x15,0x00,0x25,0x01,
        0x75,0x01,0x95,0x08,0x81,0x02,0x95,0x01,0x75,0x08,0x81,0x01,0x95,0x06,0x75,0x08,0x15,0x00,
        0x25,0x65,0x19,0x00,0x29,0x65,0x81,0x00,0xC0,
        0x05,0x0C,0x09,0x01,0xA1,0x01,0x85,0x02,0x15,0x00,0x26,0xFF,0x03,0x19,0x00,0x2A,0xFF,0x03,
        0x75,0x10,0x95,0x01,0x81,0x00,0xC0
    ).map { it.toByte() }.toByteArray()

    private val consumer = mapOf(3 to 0x223, 4 to 0x224, 24 to 0xE9, 25 to 0xEA, 26 to 0x30, 82 to 0x40,
        85 to 0xCD, 87 to 0xB5, 88 to 0xB6, 164 to 0xE2, 166 to 0x9C, 167 to 0x9D)

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(device: BluetoothDevice?, registered: Boolean) {
            this@BtLink.registered = registered
            if (registered && tv == null) pick()
        }
        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            if (state == BluetoothProfile.STATE_CONNECTED) { tv = device; dialog?.dismiss(); status("Bluetooth: ${device.name}") }
            if (state == BluetoothProfile.STATE_DISCONNECTED) { tv = null; status("Bluetooth disconnected") }
        }
    }

    init {
        val ok = adapter.getProfileProxy(act, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (closed) { adapter.closeProfileProxy(profile, proxy); return }
                hid = proxy as BluetoothHidDevice
                register()
            }
            override fun onServiceDisconnected(profile: Int) { hid = null; registered = false }
        }, BluetoothProfile.HID_DEVICE)
        if (!ok) status("No Bluetooth remote support on this phone. Use Wi-Fi")
        act.window.decorView.postDelayed({
            if (hid == null && !closed) status("No Bluetooth remote support on this phone. Use Wi-Fi")
        }, 5000)
    }

    private fun register() {
                val sdp = BluetoothHidDeviceAppSdpSettings("ZapRemote", "Remote", "TVRemote",
                    BluetoothHidDevice.SUBCLASS1_COMBO, descriptor)
        if (hid?.registerApp(sdp, null, null, act.mainExecutor, callback) != true)
            status("Bluetooth not ready. Close other remote apps and try again")
    }

    fun resume() { if (!registered) register() }
    fun choose() { if (registered) pick() else register() }

    private fun pick() {
        dialog?.dismiss()
        val paired = adapter.bondedDevices.toList()
        if (paired.isEmpty()) return pairNew()
        dialog = AlertDialog.Builder(act).setTitle("Tap your TV")
            .setItems(paired.map { it.name ?: it.address }.toTypedArray()) { _, i ->
                status("Connecting to ${paired[i].name}…")
                hid?.connect(paired[i])
            }
            .setPositiveButton("Pair new TV") { _, _ -> pairNew() }.show()
    }

    private fun pairNew() {
        status("Phone name: ${adapter.name}")
        dialog = AlertDialog.Builder(act).setTitle("Pair new TV")
            .setMessage("On TV: Settings > Remotes & accessories > Pair accessory.\n\nThen tap Make visible and choose \"${adapter.name}\" on the TV.\n\nNot listed? Tap Phone settings, pair with the TV there, then come back.")
            .setPositiveButton("Make visible") { _, _ ->
                act.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300))
            }
            .setNegativeButton("Phone settings") { _, _ -> act.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            .show()
    }

    private fun usage(c: Int) = when (c) {
        in 29..54 -> c - 25
        in 8..16 -> c + 22
        7 -> 0x27
        77 -> 0x1F
        19 -> 0x52
        20 -> 0x51
        21 -> 0x50
        22 -> 0x4F
        23, 66 -> 0x28
        67 -> 0x2A
        62 -> 0x2C
        69 -> 0x2D
        55 -> 0x36
        56 -> 0x37
        else -> 0
    }

    override fun key(code: Int, shift: Boolean) {
        io.execute {
            val h = hid ?: return@execute
            val d = tv ?: return@execute
            val media = consumer[code]
            val id = if (media != null) 2 else 1
            val down = if (media != null) byteArrayOf(media.toByte(), (media shr 8).toByte())
            else ByteArray(8).also {
                if (shift || code == 77) it[0] = 2
                it[2] = usage(code).toByte()
            }
            h.sendReport(d, id, down)
            Thread.sleep(20)
            h.sendReport(d, id, ByteArray(down.size))
            Thread.sleep(10)
        }
    }

    override fun close() {
        closed = true
        dialog?.dismiss()
        io.shutdown()
        val h = hid ?: return
        tv?.let { h.disconnect(it) }
        h.unregisterApp()
        adapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, h)
        hid = null
    }
}
