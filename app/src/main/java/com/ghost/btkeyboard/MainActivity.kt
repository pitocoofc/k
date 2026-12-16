package com.ghost.btkeyboard

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.Normalizer
import java.util.concurrent.Executors

private data class Stroke(val mod: Int, val key: Int)

@SuppressLint("MissingPermission", "ClickableViewAccessibility")
class MainActivity : Activity() {

    companion object {
        private const val SHIFT = 0x02
        private const val ABNT2 = "ABNT2"
        private const val US = "US"

        // Descritor HID: teclado padrão (report id 1, 8 bytes: modificadores, reservado, 6 teclas)
        private val HID_DESC: ByteArray = intArrayOf(
            0x05, 0x01, 0x09, 0x06, 0xA1, 0x01, 0x85, 0x01,
            0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01,
            0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
            0x95, 0x01, 0x75, 0x08, 0x81, 0x01,
            0x95, 0x05, 0x75, 0x01, 0x05, 0x08, 0x19, 0x01, 0x29, 0x05, 0x91, 0x02,
            0x95, 0x01, 0x75, 0x03, 0x91, 0x01,
            0x95, 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65,
            0x05, 0x07, 0x19, 0x00, 0x29, 0x65, 0x81, 0x00,
            0xC0
        ).map { it.toByte() }.toByteArray()
    }

    // ---------- estado ----------
    private lateinit var status: TextView
    private lateinit var kbd: LinearLayout
    private lateinit var prefs: SharedPreferences

    private var adapter: BluetoothAdapter? = null
    @Volatile private var hid: BluetoothHidDevice? = null
    @Volatile private var host: BluetoothDevice? = null

    private var layout = ABNT2
    private val sender = Executors.newSingleThreadExecutor()

    private val mapUs = HashMap<Char, List<Stroke>>()
    private val mapAbnt = HashMap<Char, List<Stroke>>()

    private var shiftOn = false
    private var ctrlOn = false
    private var altOn = false
    private var altGrOn = false
    private var winOn = false
    private val modButtons = HashMap<String, Button>()
    private val charKeys = ArrayList<Triple<Button, Char, Char>>()

    // ---------- ciclo de vida ----------
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        layout = prefs.getString("layout", ABNT2) ?: ABNT2
        buildTables()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111111"))
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }

        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            setPadding(dp(6), dp(4), dp(6), dp(4))
            text = "Iniciando..."
        }
        root.addView(status)

        // linha de botões do topo
        val top = hRow(dp(40))
        val bVisible = mkBtn("Visível")
        bVisible.setOnClickListener {
            val i = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
            i.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
            startActivity(i)
        }
        val bConnect = mkBtn("Conectar")
        bConnect.setOnClickListener { showDevices() }
        val bLayout = mkBtn(layout)
        bLayout.setOnClickListener {
            layout = if (layout == ABNT2) US else ABNT2
            prefs.edit().putString("layout", layout).apply()
            bLayout.text = layout
            buildKeyboard()
        }
        top.addView(bVisible)
        top.addView(bConnect)
        top.addView(bLayout)
        root.addView(top)

        // campo de texto (usa o teclado do celular, com acentos e colar)
        val textRow = hRow(dp(46))
        val et = EditText(this).apply {
            hint = "Digite aqui e toque Enviar"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            textSize = 14f
            maxLines = 3
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        val bSend = mkBtn("Enviar")
        bSend.layoutParams = LinearLayout.LayoutParams(dp(84), ViewGroup.LayoutParams.MATCH_PARENT)
        bSend.setOnClickListener {
            val t = et.text.toString()
            if (t.isNotEmpty() && connected()) {
                typeText(t)
                et.setText("")
            }
        }
        textRow.addView(et)
        textRow.addView(bSend)
        root.addView(textRow)

        // linha de funções (rolável)
        val scroll = HorizontalScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38))
            isHorizontalScrollBarEnabled = false
        }
        val funcRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val funcs = listOf("Esc" to 0x29) +
                (1..12).map { "F$it" to (0x39 + it) } +
                listOf(
                    "PrtSc" to 0x46, "Ins" to 0x49, "Del" to 0x4C, "Home" to 0x4A,
                    "End" to 0x4D, "PgUp" to 0x4B, "PgDn" to 0x4E
                )
        for ((name, code) in funcs) {
            val b = spec(name, code, 1f)
            b.layoutParams = LinearLayout.LayoutParams(dp(50), ViewGroup.LayoutParams.MATCH_PARENT)
                .also { it.setMargins(dp(1), dp(1), dp(1), dp(1)) }
            funcRow.addView(b)
        }
        scroll.addView(funcRow)
        root.addView(scroll)

        // teclado na tela
        kbd = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        root.addView(kbd)
        buildKeyboard()

        setContentView(root)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasBtPerm()) {
            requestPermissions(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE
                ), 1
            )
        } else {
            startHid()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasBtPerm()) startHid() else setStatus("Sem permissão de Bluetooth. Conceda nas configurações do app.")
    }

    override fun onDestroy() {
        try {
            hid?.unregisterApp()
            adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, hid)
        } catch (e: Exception) {
        }
        super.onDestroy()
    }

    // ---------- Bluetooth HID ----------
    private fun hasBtPerm(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            runOnUiThread {
                if (registered) setStatus("Pronto. Toque em Visível e pareie pelo Windows, ou toque em Conectar.")
                else setStatus("HID não registrado.")
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            runOnUiThread {
                when (state) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        host = device
                        setStatus("Conectado a " + (device?.name ?: device?.address))
                    }
                    BluetoothProfile.STATE_CONNECTING -> setStatus("Conectando...")
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        if (host?.address == device?.address) host = null
                        setStatus("Desconectado. Conecte pelo Windows ou toque em Conectar.")
                    }
                }
            }
        }
    }

    private fun startHid() {
        val bm = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val ad = bm.adapter
        if (ad == null || !ad.isEnabled) {
            setStatus("Ligue o Bluetooth e reabra o app.")
            return
        }
        adapter = ad
        val ok = ad.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (profile != BluetoothProfile.HID_DEVICE) return
                val h = proxy as BluetoothHidDevice
                hid = h
                val sdp = BluetoothHidDeviceAppSdpSettings(
                    "Ghost Keyboard", "Teclado Bluetooth", "Ghost",
                    BluetoothHidDevice.SUBCLASS1_KEYBOARD, HID_DESC
                )
                val reg = h.registerApp(sdp, null, null, mainExecutor, hidCallback)
                if (!reg) runOnUiThread {
                    setStatus("Falha ao registrar HID (comum em Xiaomi/HyperOS). Veja o README.")
                }
            }

            override fun onServiceDisconnected(profile: Int) {
                if (profile == BluetoothProfile.HID_DEVICE) {
                    hid = null
                    host = null
                    runOnUiThread { setStatus("Serviço HID desconectado.") }
                }
            }
        }, BluetoothProfile.HID_DEVICE)
        if (!ok) setStatus("Este aparelho/ROM não oferece o perfil HID Device.")
    }

    private fun showDevices() {
        val h = hid
        val ad = adapter
        if (h == null || ad == null) {
            toast("HID ainda não iniciou")
            return
        }
        val list = ad.bondedDevices.toList()
        if (list.isEmpty()) {
            toast("Pareie o PC primeiro (Windows > Adicionar dispositivo > Bluetooth)")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Conectar a...")
            .setItems(list.map { it.name ?: it.address }.toTypedArray()) { _, i ->
                h.connect(list[i])
            }
            .show()
    }

    private fun connected(): Boolean {
        if (hid == null || host == null) {
            toast("Não conectado ao PC")
            return false
        }
        return true
    }

    // ---------- envio de relatórios ----------
    private fun rawSend(mod: Int, key: Int) {
        val h = hid ?: return
        val d = host ?: return
        val r = ByteArray(8)
        r[0] = mod.toByte()
        r[2] = key.toByte()
        h.sendReport(d, 1, r)
    }

    private fun rawAsync(mod: Int, key: Int) {
        sender.execute { rawSend(mod, key) }
    }

    private fun releaseKey() {
        rawAsync(0, 0)
    }

    private fun tapMod(mod: Int) {
        sender.execute {
            rawSend(mod, 0)
            Thread.sleep(20)
            rawSend(0, 0)
        }
    }

    private fun playStrokes(seq: List<Stroke>) {
        sender.execute {
            for (s in seq) {
                rawSend(s.mod, s.key)
                Thread.sleep(10)
                rawSend(0, 0)
                Thread.sleep(10)
            }
        }
    }

    private fun typeText(t: String) {
        val seq = ArrayList<Stroke>()
        for (c in t) seq.addAll(strokesFor(c))
        playStrokes(seq)
    }

    // ---------- layouts ----------
    private fun put(m: HashMap<Char, List<Stroke>>, chars: String, keys: IntArray, mod: Int) {
        for (i in chars.indices) m[chars[i]] = listOf(Stroke(mod, keys[i]))
    }

    private fun buildTables() {
        val digits = IntArray(10) { 0x1E + it }
        for (m in listOf(mapUs, mapAbnt)) {
            for (i in 0 until 26) {
                m['a' + i] = listOf(Stroke(0, 0x04 + i))
                m['A' + i] = listOf(Stroke(SHIFT, 0x04 + i))
            }
            put(m, "1234567890", digits, 0)
            m[' '] = listOf(Stroke(0, 0x2C))
            m['\n'] = listOf(Stroke(0, 0x28))
            m['\t'] = listOf(Stroke(0, 0x2B))
        }

        // US
        put(mapUs, "!@#\$%^&*()", digits, SHIFT)
        val kUs = intArrayOf(0x2D, 0x2E, 0x2F, 0x30, 0x31, 0x33, 0x34, 0x35, 0x36, 0x37, 0x38)
        put(mapUs, "-=[]\\;'`,./", kUs, 0)
        put(mapUs, "_+{}|:\"~<>?", kUs, SHIFT)

        // ABNT2 (as teclas físicas enviadas são as do ABNT2)
        put(mapAbnt, "!@#\$%¨&*()", digits, SHIFT)
        val kA = intArrayOf(0x35, 0x2D, 0x2E, 0x2F, 0x30, 0x32, 0x33, 0x34, 0x64, 0x36, 0x37, 0x38, 0x87)
        put(mapAbnt, "'-=´[]ç~\\,.;/", kA, 0)
        put(mapAbnt, "\"_+`{}Ç^|<>:?", kA, SHIFT)
        // teclas mortas: seguem de espaço para sair o próprio símbolo
        mapAbnt['¨'] = listOf(Stroke(SHIFT, 0x23), Stroke(0, 0x2C))
        for (ch in "´`~^") mapAbnt[ch] = mapAbnt[ch]!! + Stroke(0, 0x2C)
    }

    private fun strokesFor(c: Char): List<Stroke> {
        val m = if (layout == ABNT2) mapAbnt else mapUs
        m[c]?.let { return it }
        if (layout == ABNT2) {
            val n = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
            if (n.length == 2) {
                val dead = when (n[1]) {
                    '\u0301' -> Stroke(0, 0x2F)      // ´
                    '\u0300' -> Stroke(SHIFT, 0x2F)  // `
                    '\u0303' -> Stroke(0, 0x34)      // ~
                    '\u0302' -> Stroke(SHIFT, 0x34)  // ^
                    '\u0308' -> Stroke(SHIFT, 0x23)  // ¨
                    else -> null
                }
                val base = m[n[0]]
                if (dead != null && base != null) return listOf(dead) + base
            }
        }
        return emptyList()
    }

    // ---------- teclado na tela ----------
    private fun modBits(): Int =
        (if (ctrlOn) 0x01 else 0) or (if (altOn) 0x04 else 0) or
                (if (winOn) 0x08 else 0) or (if (altGrOn) 0x40 else 0)

    private fun clearOneShots() {
        shiftOn = false; ctrlOn = false; altOn = false; altGrOn = false; winOn = false
        refreshMods()
    }

    private fun refreshMods() {
        modButtons["Shift"]?.let { paint(it, shiftOn) }
        modButtons["Ctrl"]?.let { paint(it, ctrlOn) }
        modButtons["Alt"]?.let { paint(it, altOn) }
        modButtons["AltGr"]?.let { paint(it, altGrOn) }
        modButtons["Win"]?.let { paint(it, winOn) }
        for ((b, base, sh) in charKeys) b.text = (if (shiftOn) sh else base).toString()
    }

    private fun pressChar(c: Char) {
        if (!connected()) return
        var st = strokesFor(c)
        if (st.isEmpty()) return
        // tecla morta no teclado na tela: não manda o espaço, para poder compor (ex.: ~ + a)
        if (layout == ABNT2 && c in "´`~^¨") st = st.dropLast(1)
        val extra = modBits()
        if (st.size == 1) rawAsync(st[0].mod or extra, st[0].key) else playStrokes(st)
        clearOneShots()
    }

    private fun pressSpecial(key: Int) {
        if (!connected()) return
        val m = modBits() or (if (shiftOn) SHIFT else 0)
        rawAsync(m, key)
        clearOneShots()
    }

    private fun buildKeyboard() {
        kbd.removeAllViews()
        charKeys.clear()
        modButtons.clear()

        val rows = if (layout == ABNT2) listOf(
            listOf("'\"", "1!", "2@", "3#", "4$", "5%", "6¨", "7&", "8*", "9(", "0)", "-_", "=+"),
            listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "´`", "[{"),
            listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", "ç", "~^", "]}"),
            listOf("\\|", "z", "x", "c", "v", "b", "n", "m", ",<", ".>", ";:", "/?")
        ) else listOf(
            listOf("`~", "1!", "2@", "3#", "4$", "5%", "6^", "7&", "8*", "9(", "0)", "-_", "=+"),
            listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p", "[{", "]}", "\\|"),
            listOf("a", "s", "d", "f", "g", "h", "j", "k", "l", ";:", "'\""),
            listOf("z", "x", "c", "v", "b", "n", "m", ",<", ".>", "/?")
        )

        rows.forEachIndexed { idx, keys ->
            val r = newRow()
            when (idx) {
                1 -> r.addView(spec("Tab", 0x2B, 1.5f))
                2 -> r.addView(spec("Caps", 0x39, 1.7f))
                3 -> r.addView(modBtn("Shift").also { w(it, 1.8f) })
            }
            for (k in keys) r.addView(charKey(k))
            when (idx) {
                0 -> r.addView(spec("⌫", 0x2A, 1.8f))
                2 -> r.addView(spec("Enter", 0x28, 2f))
            }
            kbd.addView(r)
        }

        val bottom = newRow()
        bottom.addView(modBtn("Ctrl"))
        bottom.addView(modBtn("Win"))
        bottom.addView(modBtn("Alt"))
        bottom.addView(spec("Espaço", 0x2C, 4f))
        bottom.addView(modBtn("AltGr"))
        bottom.addView(spec("←", 0x50, 1f))
        bottom.addView(spec("↑", 0x52, 1f))
        bottom.addView(spec("↓", 0x51, 1f))
        bottom.addView(spec("→", 0x4F, 1f))
        kbd.addView(bottom)

        refreshMods()
    }

    private fun charKey(def: String): Button {
        val base = def[0]
        val sh = if (def.length > 1) def[1] else base.uppercaseChar()
        val b = holdBtn(base.toString(), 1f) { pressChar(if (shiftOn) sh else base) }
        charKeys.add(Triple(b, base, sh))
        return b
    }

    private fun spec(label: String, key: Int, weight: Float): Button =
        holdBtn(label, weight) { pressSpecial(key) }

    private fun modBtn(name: String): Button {
        val b = mkBtn(name)
        modButtons[name] = b
        b.setOnClickListener {
            when (name) {
                "Shift" -> shiftOn = !shiftOn
                "Ctrl" -> ctrlOn = !ctrlOn
                "Alt" -> altOn = !altOn
                "AltGr" -> altGrOn = !altGrOn
                "Win" -> winOn = !winOn
            }
            refreshMods()
        }
        if (name == "Win") {
            b.setOnLongClickListener {
                if (connected()) tapMod(0x08)
                true
            }
        }
        return b
    }

    // ---------- helpers de UI ----------
    private fun dp(n: Int): Int = (n * resources.displayMetrics.density).toInt()

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun setStatus(s: String) {
        status.text = s
    }

    private fun paint(b: Button, on: Boolean) {
        b.setBackgroundColor(Color.parseColor(if (on) "#0a84ff" else "#2e2e2e"))
    }

    private fun hRow(h: Int): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h)
    }

    private fun newRow(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
    }

    private fun w(b: Button, weight: Float) {
        (b.layoutParams as LinearLayout.LayoutParams).weight = weight
    }

    private fun mkBtn(label: String): Button = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        minWidth = 0
        minHeight = 0
        minimumWidth = 0
        minimumHeight = 0
        setPadding(0, 0, 0, 0)
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.parseColor("#2e2e2e"))
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            .also { it.setMargins(dp(1), dp(1), dp(1), dp(1)) }
    }

    // botão que envia ao tocar e solta ao levantar o dedo (repetição automática no PC ao segurar)
    private fun holdBtn(label: String, weight: Float, down: () -> Unit): Button {
        val b = mkBtn(label)
        w(b, weight)
        b.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.setBackgroundColor(Color.parseColor("#5a5a5a"))
                    down()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.setBackgroundColor(Color.parseColor("#2e2e2e"))
                    releaseKey()
                }
            }
            true
        }
        return b
    }
}
