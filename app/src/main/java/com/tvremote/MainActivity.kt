package com.tvremote

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.*
import android.view.*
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

private val KEY = 0xFF353943.toInt()
private val PRESSED = 0xFF2DD4BF.toInt()
private val DARK = 0xFF0E1014.toInt()

class MainActivity : Activity() {
    private var link: Link? = null
    private lateinit var status: TextView
    private lateinit var led: View
    private lateinit var body: LinearLayout

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        permissions()
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            setPadding(dp(18), dp(18), dp(18), dp(32))
            background = shell()
        }
        body.addView(View(this).apply { background = shape(0xFF4A1016.toInt(), 6) },
            LinearLayout.LayoutParams(dp(64), dp(9)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(8) })
        led = View(this).apply { background = shape(0xFFFF4D4D.toInt(), 8); alpha = 0.15f }
        body.addView(led, LinearLayout.LayoutParams(dp(10), dp(10)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        status = TextView(this).apply { text = "Not connected"; gravity = Gravity.CENTER; setTextColor(Color.LTGRAY) }
        body.addView(status)
        row(button("Bluetooth") { bluetooth() }, button("Wi-Fi") { wifi() }, w = 130, h = 42)
        row(button("power", 0xFFD93A3A.toInt()) { press(26) }, button("mic", 0xFF2563EB.toInt()) { voice() })

        var last = ""
        val box = EditText(this).apply {
            hint = "Type here to type on TV"
            setSingleLine()
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            background = shape(DARK, 24)
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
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
        body.addView(box, gapAbove())

        body.addView(DPad(this, ::press), LinearLayout.LayoutParams(dp(230), dp(230)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(18)
        })
        row(button("back") { press(4) }, button("home") { press(3) }, button("menu") { press(82) })
        row(rocker("VOL", 24, 25), button("mute") { press(164) }, rocker("CH", 166, 167), h = 150)
        row(button("prev") { press(88) }, button("play") { press(85) }, button("next") { press(87) })
        for (n in listOf(1, 4, 7)) row(digit(n), digit(n + 1), digit(n + 2))
        row(button("del", repeat = true) { press(67) }, digit(0), button("enter") { press(66) })

        body.addView(TextView(this).apply {
            text = "ZapRemote"; gravity = Gravity.CENTER; letterSpacing = 0.3f; setTextColor(0xFF8B93A1.toInt())
        }, gapAbove())

        val page = FrameLayout(this).apply {
            setPadding(0, dp(28), 0, dp(28))
            val width = minOf(resources.displayMetrics.widthPixels - dp(24), dp(360))
            addView(body, FrameLayout.LayoutParams(width, -2, Gravity.CENTER_HORIZONTAL))
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.BLACK); addView(page) })
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun shape(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun shell(): Drawable {
        val rim = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(0xFF747B87.toInt(), 0xFF22252C.toInt(), 0xFF747B87.toInt())).apply { cornerRadius = dp(56).toFloat() }
        val face = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xFF2B2F38.toInt(), 0xFF0D0F13.toInt())).apply { cornerRadius = dp(52).toFloat() }
        return LayerDrawable(arrayOf(rim, face)).apply { setLayerInset(1, dp(4), dp(3), dp(4), dp(6)) }
    }

    private fun key3d(color: Int): Drawable {
        fun light(c: Int) = minOf(255, c + 34)
        val top = Color.rgb(light(Color.red(color)), light(Color.green(color)), light(Color.blue(color)))
        val edge = GradientDrawable().apply { setColor(Color.BLACK); cornerRadius = dp(40).toFloat() }
        val face = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(top, color)).apply {
            cornerRadius = dp(40).toFloat()
            setStroke(dp(1), 0x33FFFFFF)
        }
        return LayerDrawable(arrayOf(edge, face)).apply { setLayerInset(1, dp(2), dp(1), dp(2), dp(4)) }
    }

    private fun gapAbove() = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }
    private fun digit(n: Int) = button("$n") { press(7 + n) }

    @SuppressLint("ClickableViewAccessibility")
    private fun button(label: String, color: Int = KEY, repeat: Boolean = false, action: () -> Unit) = TextView(this).apply {
        if (label in ICONS) foreground = SvgIcon(ICONS.getValue(label)) else text = label
        contentDescription = label
        textSize = 19f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = if (color == 0) RippleDrawable(ColorStateList.valueOf(PRESSED), null, shape(-1, 40))
            else RippleDrawable(ColorStateList.valueOf(PRESSED), key3d(color), null)
        elevation = if (color == 0) 0f else dp(6).toFloat()
        setOnTouchListener { v, e ->
            val scale = if (e.action == MotionEvent.ACTION_DOWN || e.action == MotionEvent.ACTION_MOVE) 0.9f else 1f
            v.animate().scaleX(scale).scaleY(scale).setDuration(60).start()
            false
        }
        setOnClickListener { action() }
        if (repeat) setOnLongClickListener { v ->
            object : Runnable {
                override fun run() { if (v.isPressed) { action(); v.postDelayed(this, 150) } }
            }.run()
            true
        }
    }

    private fun rocker(label: String, up: Int, down: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = key3d(KEY)
        addView(button("plus", 0, repeat = true) { press(up) }, LinearLayout.LayoutParams(-1, dp(54)))
        addView(TextView(context).apply { text = label; gravity = Gravity.CENTER; setTextColor(Color.LTGRAY) },
            LinearLayout.LayoutParams(-1, dp(42)))
        addView(button("minus", 0, repeat = true) { press(down) }, LinearLayout.LayoutParams(-1, dp(54)))
    }

    private fun row(vararg views: View, w: Int = 64, h: Int = 56) {
        val r = LinearLayout(this)
        for (v in views) {
            val height = if (v is LinearLayout || h != 150) h else 64
            r.addView(FrameLayout(this).apply { addView(v, FrameLayout.LayoutParams(dp(w), dp(height), Gravity.CENTER)) },
                LinearLayout.LayoutParams(0, dp(h + 6), 1f))
        }
        body.addView(r, gapAbove())
    }

    private fun press(code: Int) {
        body.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        body.playSoundEffect(SoundEffectConstants.CLICK)
        led.alpha = 1f
        led.animate().alpha(0.15f).setDuration(250).start()
        val l = link
        if (l == null) status.text = "Connect first" else l.key(code)
    }

    private fun toast(s: String) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show() }
    private fun show(s: String) = runOnUiThread { status.text = s }

    private fun permissions() {
        if (Build.VERSION.SDK_INT >= 31) requestPermissions(
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE), 1)
    }

    private var wantBt = false

    private fun bluetooth() {
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            wantBt = true
            return permissions()
        }
        if (getSystemService(BluetoothManager::class.java).adapter?.isEnabled != true)
            return startActivityForResult(Intent("android.bluetooth.adapter.action.REQUEST_ENABLE"), 3)
        (link as? BtLink)?.let { return it.choose() }
        link?.close()
        show("Starting Bluetooth…")
        link = BtLink(this, ::show)
    }

    override fun onRequestPermissionsResult(request: Int, names: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(request, names, results)
        if (!wantBt) return
        wantBt = false
        if (results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) bluetooth()
        else show("Allow Nearby devices in this app's settings")
    }

    override fun onResume() {
        super.onResume()
        (link as? BtLink)?.resume()
    }

    /** Lists Android TVs on this Wi-Fi, or joined to this phone's hotspot. */
    private fun wifi() {
        val nsd = getSystemService(NsdManager::class.java)
        val names = ArrayAdapter<String>(this, android.R.layout.simple_list_item_1)
        val picks = ArrayList<() -> Unit>()
        fun add(name: String, pick: () -> Unit) {
            if (names.getPosition(name) < 0) { picks.add(pick); names.add(name) }
        }
        val search = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(s: NsdServiceInfo) = runOnUiThread { add(s.serviceName) { resolve(nsd, s) } }
            override fun onServiceLost(s: NsdServiceInfo) {}
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, error: Int) {}
            override fun onStopDiscoveryFailed(type: String, error: Int) {}
        }
        nsd.discoverServices("_androidtvremote2._tcp", NsdManager.PROTOCOL_DNS_SD, search)
        val dialog = AlertDialog.Builder(this).setTitle("Searching for TVs…")
            .setAdapter(names) { _, i -> picks[i]() }
            .setNeutralButton("Type IP") { _, _ ->
                ask("TV IP address", getPreferences(MODE_PRIVATE).getString("ip", "") ?: "") { connect(it) }
            }
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { runCatching { nsd.stopServiceDiscovery(search) } }
            .show()
        scan({ ip -> add("TV at $ip") { connect(ip) } }) {
            dialog.setTitle(if (names.count == 0) "No TV found. Is it on your hotspot?" else "Tap your TV")
        }
    }

    private fun resolve(nsd: NsdManager, info: NsdServiceInfo) {
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onServiceResolved(s: NsdServiceInfo) {
                val ip = s.host?.hostAddress ?: return
                runOnUiThread { connect(ip) }
            }
            override fun onResolveFailed(s: NsdServiceInfo, error: Int) = show("Could not reach that TV. Try again")
        })
    }

    /** Tries the TV remote port on every address of the hotspot or Wi-Fi network. */
    private fun scan(found: (String) -> Unit, done: () -> Unit) = thread {
        val mobile = listOf("rmnet", "ccmni", "seth", "pdp", "wwan", "clat", "tun", "ppp", "dummy")
        val mine = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { n -> n.isUp && !n.isLoopback && mobile.none { it in n.name } }
                .flatMap { it.inetAddresses.toList() }
                .filter { it is Inet4Address && it.isSiteLocalAddress }
                .mapNotNull { it.hostAddress }
        }.getOrDefault(emptyList())
        val pool = Executors.newFixedThreadPool(64)
        for (own in mine) for (n in 1..254) {
            val ip = own.substringBeforeLast('.') + ".$n"
            if (ip != own) pool.execute {
                runCatching { Socket().use { it.connect(InetSocketAddress(ip, 6466), 700) } }
                    .onSuccess { runOnUiThread { found(ip) } }
            }
        }
        pool.shutdown()
        pool.awaitTermination(30, TimeUnit.SECONDS)
        runOnUiThread(done)
    }

    private fun connect(ip: String) {
        getPreferences(MODE_PRIVATE).edit().putString("ip", ip).apply()
        link?.close()
        show("Connecting…")
        link = WifiLink(ip, { done -> runOnUiThread { ask("Code shown on TV", "", done) } }, ::show)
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
        if (request == 3) { if (result == RESULT_OK) bluetooth(); return }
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

/** Round navigation pad: the pressed side lights up, holding repeats. */
class DPad(context: Context, private val onKey: (Int) -> Unit) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private var held = 0
    private val chevron = SvgIcon("M5 15 L12 8 L19 15", 1f)
    private val again = object : Runnable { override fun run() { onKey(held); postDelayed(this, 150) } }

    override fun onDraw(canvas: Canvas) {
        val c = width / 2f
        paint.color = KEY
        canvas.drawCircle(c, c, c, paint)
        paint.color = PRESSED
        val start = mapOf(22 to -45f, 20 to 45f, 21 to 135f, 19 to 225f)[held]
        if (start != null) canvas.drawArc(0f, 0f, c * 2, c * 2, start, 90f, true, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = c * 0.025f
        paint.color = 0x55FFFFFF
        canvas.drawCircle(c, c, c * 0.97f, paint)
        canvas.drawCircle(c, c, c * 0.46f, paint)
        paint.style = Paint.Style.FILL
        paint.color = if (held == 23) PRESSED else DARK
        canvas.drawCircle(c, c, c * 0.42f, paint)
        paint.color = Color.WHITE
        paint.textSize = c * 0.17f
        val mid = paint.textSize * 0.35f
        val half = (c * 0.16f).toInt()
        val edge = (c * 0.12f).toInt()
        chevron.setBounds(c.toInt() - half, edge, c.toInt() + half, edge + 2 * half)
        for (i in 0..3) { canvas.save(); canvas.rotate(i * 90f, c, c); chevron.draw(canvas); canvas.restore() }
        canvas.drawText("OK", c, c + mid, paint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.x - width / 2f
                val y = event.y - height / 2f
                val distance = kotlin.math.hypot(x, y)
                if (distance > width / 2f) return false
                held = if (distance < width * 0.21f) 23
                    else if (kotlin.math.abs(x) > kotlin.math.abs(y)) (if (x > 0) 22 else 21)
                    else if (y > 0) 20 else 19
                parent.requestDisallowInterceptTouchEvent(true)
                onKey(held)
                if (held != 23) postDelayed(again, 400)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(again)
                held = 0
                invalidate()
            }
        }
        return true
    }
}

/** SVG path data on a 24x24 view box (absolute M, L, C and Z commands). */
private val ICONS = mapOf(
    "power" to "M12 3 L12 12 M7 6 C4.5 7.5 3 10 3 13 C3 18 7 22 12 22 C17 22 21 18 21 13 C21 10 19.5 7.5 17 6",
    "mic" to "M9 6 C9 2 15 2 15 6 L15 11 C15 15 9 15 9 11 Z M5 11 C5 20 19 20 19 11 M12 18 L12 22",
    "back" to "M9 5 L3 11 L9 17 M3 11 L15 11 C22 11 22 20 15 20",
    "home" to "M3 11 L12 3 L21 11 M6 9 L6 21 L18 21 L18 9",
    "menu" to "M4 6 L20 6 M4 12 L20 12 M4 18 L20 18",
    "mute" to "M3 9 L7 9 L12 4 L12 20 L7 15 L3 15 Z M16 9 L22 15 M22 9 L16 15",
    "prev" to "M5 5 L5 19 M19 5 L9 12 L19 19 Z",
    "play" to "M4 5 L13 12 L4 19 Z M17 5 L17 19 M21 5 L21 19",
    "next" to "M19 5 L19 19 M5 5 L15 12 L5 19 Z",
    "del" to "M8 5 L22 5 L22 19 L8 19 L2 12 Z M11 9 L17 15 M17 9 L11 15",
    "enter" to "M20 5 L20 13 L4 13 M9 8 L4 13 L9 18",
    "plus" to "M12 5 L12 19 M5 12 L19 12",
    "minus" to "M5 12 L19 12"
)

class SvgIcon(data: String, private val scale: Float = 0.42f) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = 2.2f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path().apply {
        for (m in Regex("([MLCZ])([^MLCZ]*)").findAll(data)) {
            val n = m.groupValues[2].trim().split(" ").mapNotNull { it.toFloatOrNull() }
            when (m.groupValues[1]) {
                "M" -> moveTo(n[0], n[1])
                "L" -> lineTo(n[0], n[1])
                "C" -> cubicTo(n[0], n[1], n[2], n[3], n[4], n[5])
                else -> close()
            }
        }
    }
    override fun draw(canvas: Canvas) {
        val side = minOf(bounds.width(), bounds.height()) * scale
        canvas.save()
        canvas.translate(bounds.exactCenterX() - side / 2, bounds.exactCenterY() - side / 2)
        canvas.scale(side / 24, side / 24)
        canvas.drawPath(path, paint)
        canvas.restore()
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
