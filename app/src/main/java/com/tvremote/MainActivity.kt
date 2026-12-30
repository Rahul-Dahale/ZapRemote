package com.tvremote

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.os.Build
import android.os.Bundle
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.*

/** Both connection types accept Android key codes. */
interface Link {
    fun key(code: Int, shift: Boolean = false)
    fun close()
}

fun Link.type(text: String) = text.forEach { c ->
    val l = c.lowercaseChar()
    val code = when (l) {
        in 'a'..'z' -> 29 + (l - 'a')
        in '0'..'9' -> 7 + (l - '0')
        ' ' -> 62
        ',' -> 55
        '.' -> 56
        '-' -> 69
        '@' -> 77
        else -> 0
    }
    if (code != 0) key(code, c.isUpperCase())
}

class MainActivity : Activity() {
    private var link: Link? = null
    private lateinit var status: TextView
    private lateinit var root: LinearLayout

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 48, 32, 48) }
        status = TextView(this).apply { text = "Not connected"; textSize = 16f; gravity = Gravity.CENTER }
        root.addView(status)
        row("Bluetooth" to { bluetooth() }, "Wi-Fi" to { wifi() })

        var last = ""
        val box = EditText(this).apply { hint = "Type here to type on TV"; setSingleLine() }
        box.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: Editable) {
                val l = link ?: return
                val now = e.toString()
                val same = now.commonPrefixWith(last).length
                repeat(last.length - same) { l.key(67) }
                l.type(now.substring(same))
                last = now
            }
        })
        box.setOnEditorActionListener { _, _, _ -> press(66); true }
        root.addView(box)

        row(k("⏻ Power", 26), "🎤 Voice" to { voice() }, k("🔇 Mute", 164))
        row(gap(), k("▲", 19), gap())
        row(k("◀", 21), k("OK", 23), k("▶", 22))
        row(gap(), k("▼", 20), gap())
        row(k("↩ Back", 4), k("⌂ Home", 3), k("☰ Menu", 82))
        row(k("Vol +", 24), k("CH +", 166))
        row(k("Vol −", 25), k("CH −", 167))
        row(k("⏮", 88), k("⏯", 85), k("⏭ Next", 87))
        for (n in listOf(1, 4, 7)) row(k("$n", 7 + n), k("${n + 1}", 8 + n), k("${n + 2}", 9 + n))
        row(k("⌫", 67), k("0", 7), k("Enter", 66))
        splash(ScrollView(this).apply { addView(root) })
    }

    /** Plays the animated logo once, then shows the remote. */
    private fun splash(remote: View) {
        val gif = ImageDecoder.decodeDrawable(ImageDecoder.createSource(resources, R.raw.splash))
        setContentView(ImageView(this).apply { setImageDrawable(gif) })
        (gif as? AnimatedImageDrawable)?.start()
        window.decorView.postDelayed({ setContentView(remote); permissions() }, 1900)
    }

    private fun k(label: String, code: Int): Pair<String, () -> Unit> = label to { press(code) }
    private fun gap(): Pair<String, () -> Unit> = "" to {}

    private fun row(vararg items: Pair<String, () -> Unit>) {
        val r = LinearLayout(this)
        val height = (58 * resources.displayMetrics.density).toInt()
        for ((label, action) in items) r.addView(Button(this).apply {
            text = label
            textSize = 18f
            isAllCaps = false
            if (label.isEmpty()) visibility = View.INVISIBLE
            setOnClickListener { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); action() }
        }, LinearLayout.LayoutParams(0, height, 1f))
        root.addView(r)
    }

    private fun press(code: Int) {
        val l = link ?: return toast("Connect first")
        l.key(code)
    }

    private fun toast(s: String) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show() }
    private fun show(s: String) = runOnUiThread { status.text = s }

    private fun permissions() {
        if (Build.VERSION.SDK_INT >= 31) requestPermissions(
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE), 1)
    }

    private fun bluetooth() {
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return permissions()
        if (getSystemService(BluetoothManager::class.java).adapter?.isEnabled != true) return toast("Turn on Bluetooth first")
        link?.close()
        show("Starting Bluetooth…")
        link = BtLink(this, ::show)
    }

    private fun wifi() {
        val prefs = getPreferences(MODE_PRIVATE)
        ask("TV IP address (see TV network settings)", prefs.getString("ip", "") ?: "") { ip ->
            prefs.edit().putString("ip", ip).apply()
            link?.close()
            show("Connecting…")
            link = WifiLink(ip, { done -> runOnUiThread { ask("Code shown on TV", "", done) } }, ::show)
        }
    }

    private fun ask(title: String, initial: String, done: (String) -> Unit) {
        val input = EditText(this).apply { setText(initial); setSingleLine() }
        AlertDialog.Builder(this).setTitle(title).setView(input)
            .setPositiveButton("OK") { _, _ -> done(input.text.toString().trim()) }.show()
    }

    private fun voice() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        runCatching { startActivityForResult(i, 2) }.onFailure { toast("Voice input not available") }
    }

    /** Spoken commands press keys; anything else is typed on the TV. */
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request != 2) return
        val said = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return
        val commands = mapOf("up" to 19, "down" to 20, "left" to 21, "right" to 22, "ok" to 23,
            "back" to 4, "home" to 3, "menu" to 82, "volume up" to 24, "volume down" to 25,
            "mute" to 164, "channel up" to 166, "channel down" to 167, "play" to 85, "pause" to 85, "next" to 87)
        val code = commands[said.lowercase()]
        if (code != null) press(code) else link?.type(said) ?: toast("Connect first")
    }

    override fun onDestroy() {
        link?.close()
        super.onDestroy()
    }
}
