package com.looknote.exif

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Máy chủ FTP tối giản chạy ngay trên điện thoại để nhận ảnh từ máy ảnh Sony khi đang chụp
 * (chức năng "Auto FTP Transfer" của A7C II và các đời mới). Chỉ hỗ trợ nhận file (STOR), chế độ thụ động
 * và chủ động, không mã hoá (trên máy ảnh để "Secure Protocol" = Off).
 */
class FtpServer(
    private val c: Context,
    val port: Int,
    private val user: String,
    private val pass: String,
    private val onFile: (TetherFile) -> Unit,
    private val onLog: (String) -> Unit
) {
    @Volatile var running = false
        private set
    private var server: ServerSocket? = null
    private val saver = Executors.newSingleThreadExecutor()
    private val tmpDir = File(c.cacheDir, "tether").apply { mkdirs() }
    /** Tên & dung lượng file vừa nhận (trả lời SIZE ngay, trước khi lưu xong vào thư viện). */
    private val recent = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun start() {
        if (running) return
        running = true
        Thread {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(port))
                server = ss
                onLog("Đang chờ máy ảnh kết nối ở cổng $port")
                while (running) {
                    val s = try { ss.accept() } catch (t: Throwable) { break }
                    Thread { Session(s).run() }.apply { isDaemon = true; start() }
                }
            } catch (t: Throwable) {
                onLog("Không mở được cổng $port: ${t.message}")
            } finally {
                running = false
            }
        }.apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        try { server?.close() } catch (t: Throwable) { }
        server = null
    }

    private inner class Session(private val s: Socket) {
        private lateinit var out: OutputStream
        private var authed = false
        private var userOk = false
        private var cwd = "/"
        private var pasv: ServerSocket? = null
        private var active: InetSocketAddress? = null
        private var renameFrom: String? = null
        private val peer = s.inetAddress?.hostAddress ?: "?"

        private fun reply(line: String) { out.write((line + "\r\n").toByteArray(Charsets.UTF_8)); out.flush() }

        private fun resolve(p: String): String {
            if (p.isEmpty()) return cwd
            val raw = if (p.startsWith("/")) p else (if (cwd.endsWith("/")) cwd else "$cwd/") + p
            val parts = ArrayList<String>()
            for (seg in raw.split('/')) {
                if (seg.isEmpty() || seg == ".") continue
                if (seg == "..") { if (parts.isNotEmpty()) parts.removeAt(parts.size - 1) } else parts += seg
            }
            return "/" + parts.joinToString("/")
        }

        private fun openData(): Socket? {
            pasv?.let { ps ->
                return try { ps.soTimeout = 20000; ps.accept() } catch (t: Throwable) { null } finally { try { ps.close() } catch (t: Throwable) { }; pasv = null }
            }
            active?.let { a ->
                return try { Socket().apply { connect(a, 15000) } } catch (t: Throwable) { null } finally { active = null }
            }
            return null
        }

        private fun newPasv(): ServerSocket {
            try { pasv?.close() } catch (t: Throwable) { }
            val ps = ServerSocket()
            ps.reuseAddress = true
            ps.bind(InetSocketAddress(s.localAddress, 0))
            pasv = ps
            return ps
        }

        fun run() {
            try {
                s.soTimeout = 10 * 60 * 1000
                out = s.getOutputStream()
                val inp = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                onLog("Máy ảnh kết nối từ $peer")
                reply("220 Sony Look FTP san sang")
                while (true) {
                    val line = inp.readLine() ?: break
                    val cmd = line.substringBefore(' ').trim().uppercase(Locale.ROOT)
                    val arg = if (line.contains(' ')) line.substringAfter(' ').trim() else ""
                    if (!authed && cmd !in setOf("USER", "PASS", "QUIT", "FEAT", "SYST", "AUTH", "OPTS", "NOOP")) {
                        reply("530 Chua dang nhap"); continue
                    }
                    when (cmd) {
                        "USER" -> { userOk = arg == user; reply("331 Nhap mat khau") }
                        "PASS" -> if (userOk && arg == pass) { authed = true; reply("230 Dang nhap thanh cong"); onLog("Đăng nhập thành công ($peer)") }
                                  else { reply("530 Sai ten hoac mat khau"); onLog("Sai tên / mật khẩu từ $peer") }
                        "AUTH" -> reply("502 Khong ho tro ma hoa: tat Secure Protocol tren may anh")
                        "SYST" -> reply("215 UNIX Type: L8")
                        "FEAT" -> { reply("211-Features:"); reply(" PASV"); reply(" EPSV"); reply(" SIZE"); reply(" UTF8"); reply("211 End") }
                        "OPTS" -> reply("200 OK")
                        "PWD", "XPWD" -> reply("257 \"$cwd\" la thu muc hien tai")
                        "CWD", "XCWD" -> { cwd = resolve(arg); reply("250 OK") }
                        "CDUP", "XCUP" -> { cwd = resolve(".."); reply("250 OK") }
                        "MKD", "XMKD" -> reply("257 \"${resolve(arg)}\" da tao")
                        "RMD", "XRMD", "DELE" -> reply("250 OK")
                        "TYPE", "MODE", "STRU", "SITE", "CLNT" -> reply("200 OK")
                        "ALLO" -> reply("202 OK")
                        "REST" -> reply("350 OK")
                        "NOOP" -> reply("200 OK")
                        "STAT" -> reply("211 OK")
                        "PASV" -> {
                            val ps = newPasv()
                            val ip = (s.localAddress as? Inet4Address)?.address ?: byteArrayOf(127, 0, 0, 1)
                            val p = ps.localPort
                            reply("227 Entering Passive Mode (${ip.joinToString(",") { (it.toInt() and 255).toString() }},${p shr 8},${p and 255})")
                        }
                        "EPSV" -> { val ps = newPasv(); reply("229 Entering Extended Passive Mode (|||${ps.localPort}|)") }
                        "PORT" -> {
                            val n = arg.split(',').map { it.trim().toInt() }
                            active = InetSocketAddress(InetAddress.getByName("${n[0]}.${n[1]}.${n[2]}.${n[3]}"), n[4] * 256 + n[5])
                            reply("200 OK")
                        }
                        "EPRT" -> {
                            val d = arg.first().toString()
                            val f = arg.split(d)
                            active = InetSocketAddress(InetAddress.getByName(f[2]), f[3].toInt())
                            reply("200 OK")
                        }
                        "STOR", "APPE", "STOU" -> receive(arg)
                        "LIST", "NLST", "MLSD" -> {
                            reply("150 Danh sach")
                            openData()?.close()
                            reply("226 Xong")
                        }
                        "SIZE" -> {
                            val n = arg.substringAfterLast('/')
                            val sz = recent[n.lowercase(Locale.ROOT)] ?: TetherStore.find(n)?.size
                            if (sz != null) reply("213 $sz") else reply("550 Khong co")
                        }
                        "MDTM", "RETR" -> reply("550 Khong co")
                        "RNFR" -> { renameFrom = arg.substringAfterLast('/'); reply("350 OK") }
                        "RNTO" -> {
                            val from = renameFrom; renameFrom = null
                            val to = arg.substringAfterLast('/')
                            if (from != null) {
                                recent.remove(from.lowercase(Locale.ROOT))?.let { recent[to.lowercase(Locale.ROOT)] = it }
                                saver.execute { TetherStore.rename(c, from, to) }
                            }
                            reply("250 OK")
                        }
                        "QUIT" -> { reply("221 Tam biet"); break }
                        else -> reply("502 Lenh khong ho tro")
                    }
                }
            } catch (t: Throwable) {
                onLog("Mất kết nối với $peer")
            } finally {
                try { pasv?.close() } catch (t: Throwable) { }
                try { s.close() } catch (t: Throwable) { }
            }
        }

        private fun receive(arg: String) {
            val name = arg.substringAfterLast('/').ifBlank { "IMG_${System.currentTimeMillis()}.JPG" }
            reply("150 San sang nhan $name")
            val d = openData()
            if (d == null) { reply("425 Khong mo duoc ket noi du lieu"); return }
            val tmp = File(tmpDir, "${System.nanoTime()}_$name")
            var size = 0L
            try {
                d.getInputStream().use { inp -> tmp.outputStream().use { o -> size = inp.copyTo(o, 256 * 1024) } }
                reply("226 Da nhan")
            } catch (t: Throwable) {
                reply("426 Loi khi nhan"); tmp.delete(); return
            } finally { try { d.close() } catch (t: Throwable) { } }
            recent[name.lowercase(Locale.ROOT)] = size
            onLog("Nhận $name (${"%.1f".format(size / 1048576.0)} MB)")
            saver.execute {
                val f = TetherStore.publish(c, tmp, name, size)
                tmp.delete()
                if (f != null) onFile(f)
            }
        }
    }
}

/** Một ảnh đã nhận. */
class TetherFile(var name: String, val uri: Uri, val size: Long, val time: Long, val raw: Boolean)

/** Lưu ảnh nhận được vào thư viện (Pictures/SonyLook/Tether) và giữ danh sách của phiên. */
object TetherStore {
    val files = ArrayList<TetherFile>()
    const val DIR = "SonyLook/Tether"

    private fun mime(n: String) = when (n.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "jpg", "jpeg" -> "image/jpeg"
        "hif", "heif", "heic" -> "image/heif"
        "arw" -> "image/x-sony-arw"
        "png" -> "image/png"
        else -> null
    }

    @Synchronized fun find(name: String) = files.lastOrNull { it.name.equals(name, true) }

    fun publish(c: Context, f: File, name: String, size: Long): TetherFile? {
        val m = mime(name) ?: return null      // phim, file phụ: bỏ qua
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, m)
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + DIR)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val u = c.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            c.contentResolver.openOutputStream(u)?.use { o -> f.inputStream().use { it.copyTo(o, 256 * 1024) } }
            if (Build.VERSION.SDK_INT >= 29) {
                values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0)
                c.contentResolver.update(u, values, null, null)
            }
            val t = TetherFile(name, u, size, System.currentTimeMillis(), m == "image/x-sony-arw")
            synchronized(this) { files += t }
            t
        } catch (t: Throwable) { null }
    }

    @Synchronized fun rename(c: Context, from: String, to: String) {
        val f = files.lastOrNull { it.name.equals(from, true) } ?: return
        try {
            c.contentResolver.update(f.uri, ContentValues().apply { put(MediaStore.Images.Media.DISPLAY_NAME, to) }, null, null)
            f.name = to
        } catch (t: Throwable) { }
    }
}

/** Màn hình "Nối máy ảnh": bật máy chủ, hiện địa chỉ cần nhập vào máy ảnh và ảnh vừa nhận. */
class TetherActivity : Activity() {
    private var server: FtpServer? = null
    private lateinit var statusText: TextView
    private lateinit var addrText: TextView
    private lateinit var logText: TextView
    private lateinit var startBtn: android.widget.Button
    private lateinit var preview: ImageView
    private lateinit var strip: LinearLayout
    private lateinit var countText: TextView
    private lateinit var portEdit: EditText
    private lateinit var userEdit: EditText
    private lateinit var passEdit: EditText
    private var autoOpen = false
    private val log = ArrayList<String>()
    private val decoder = Executors.newSingleThreadExecutor()
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.darkBars(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val prefs = getSharedPreferences("tether", MODE_PRIVATE)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Ui.bg) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(6)) }
        bar.addView(Film.iconButton(this, IconDrawable.Kind.BACK, null) { finish() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)))
        bar.addView(TextView(this).apply { text = "Nối máy ảnh — nhận ảnh khi đang chụp"; textSize = 17f; typeface = Film.display; setTextColor(Ui.ink); setPadding(dp(12), 0, 0, 0) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar)

        val scroll = ScrollView(this)
        val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(4), dp(14), dp(24)) }
        scroll.addView(v)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // ----- ảnh mới nhất -----
        preview = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setBackgroundColor(android.graphics.Color.parseColor("#0B0C0D")) }
        preview.setOnClickListener { TetherStore.files.lastOrNull()?.let { open(it.uri) } }
        v.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320)))
        countText = small("Chưa nhận ảnh nào. Chạm ảnh để mở chỉnh sửa.")
        v.addView(countText)
        strip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        v.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(strip) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(92)).apply { topMargin = dp(6) })
        val actRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actRow.addView(Ui.button(this, "Chỉnh hàng loạt ảnh vừa nhận", false) {
            val list = TetherStore.files.map { it.uri }
            if (list.isEmpty()) Ui.toast(this, "Chưa có ảnh") else { Gallery.batch = list; startActivity(Intent(this, BatchActivity::class.java)) }
        }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { rightMargin = dp(6) })
        val autoBtn = Ui.button(this, "Tự mở ảnh mới: Tắt", false) { }
        autoBtn.setOnClickListener { autoOpen = !autoOpen; autoBtn.text = if (autoOpen) "Tự mở ảnh mới: Bật" else "Tự mở ảnh mới: Tắt"; Film.paintChip(this, autoBtn, autoOpen) }
        actRow.addView(autoBtn, LinearLayout.LayoutParams(0, dp(40), 1f))
        v.addView(actRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })

        // ----- máy chủ -----
        v.addView(Lum.header(this, "Máy chủ nhận ảnh", false))
        statusText = TextView(this).apply { textSize = 14f; setTextColor(Ui.ink) }
        v.addView(statusText)
        addrText = TextView(this).apply { textSize = 15f; setTextColor(Ui.accent); typeface = Film.mono; setPadding(0, dp(6), 0, dp(6)) }
        v.addView(addrText)
        fun field(label: String, value: String, number: Boolean): EditText {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(TextView(this).apply { text = label; textSize = 13f; setTextColor(Ui.mute) }, LinearLayout.LayoutParams(dp(110), ViewGroup.LayoutParams.WRAP_CONTENT))
            val e = EditText(this).apply {
                setText(value); textSize = 14f; setTextColor(Ui.ink); setSingleLine()
                inputType = if (number) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                background = Ui.rounded(this@TetherActivity, Ui.field, 8); setPadding(dp(10), dp(6), dp(10), dp(6))
            }
            row.addView(e, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            v.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
            return e
        }
        portEdit = field("Cổng (Port)", prefs.getInt("port", 2121).toString(), true)
        userEdit = field("Người dùng", prefs.getString("user", "sony") ?: "sony", false)
        passEdit = field("Mật khẩu", prefs.getString("pass", "sonylook") ?: "sonylook", false)
        startBtn = Ui.button(this, "▶ Bật nhận ảnh", true) { toggle() }
        v.addView(startBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply { topMargin = dp(10) })
        logText = small("")
        v.addView(logText)

        // ----- hướng dẫn -----
        v.addView(Lum.header(this, "Cài đặt trên máy ảnh (A7C II)", false))
        v.addView(guide(
            "1. Cho máy ảnh và điện thoại chung mạng, chọn một trong ba cách:\n" +
            "   • Cùng một Wi-Fi (nhà, studio).\n" +
            "   • Bật Điểm phát Wi-Fi của điện thoại, rồi trên máy ảnh: MENU → Network → Wi-Fi → Access Point Set. → chọn điểm phát.\n" +
            "   • Cáp USB-C (nhanh, ổn định nhất): máy ảnh MENU → Network → USB-LAN/Tethering → USB Tethering → On, cắm cáp vào điện thoại và cho phép chia sẻ.\n\n" +
            "2. Khai báo máy chủ: MENU → Network → FTP Transfer → FTP Transfer Func. → Server Setting → Server 1:\n" +
            "   • Destination Settings → Hostname: địa chỉ IP hiện ở trên (đúng mạng đang dùng)\n" +
            "   • Secure Protocol: Off · Port: số cổng ở trên · Directory: để trống\n" +
            "   • User Info Setting: người dùng / mật khẩu ở trên\n" +
            "   • Passive Mode: On\n\n" +
            "3. FTP Function: On → Connect Method: chọn đúng cách ở bước 1 → Auto FTP Transfer: On → Auto FTP Target: Still Image = All.\n" +
            "   Nên chọn loại file truyền là JPEG (hoặc RAW+JPEG nếu cần) để ảnh tới nhanh.\n\n" +
            "4. Bấm ▶ Bật nhận ảnh rồi chụp: mỗi ảnh chụp xong sẽ tự bay về đây, lưu vào Pictures/SonyLook/Tether.\n" +
            "   Giữ màn hình này mở trong lúc chụp."))

        setContentView(root)
        TetherStore.files.toList().forEach { addThumb(it) }
        updateCount()
        showAddresses()
    }

    private fun small(t: String) = TextView(this).apply { text = t; textSize = 12f; setTextColor(Ui.mute); setPadding(dp(2), dp(4), 0, dp(2)) }
    private fun guide(t: String) = TextView(this).apply { text = t; textSize = 13f; setTextColor(Ui.ink); setLineSpacing(0f, 1.15f) }

    /** Các địa chỉ IPv4 của điện thoại theo từng mạng (Wi-Fi, điểm phát, USB). */
    private fun addresses(): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                val n = ni.name.lowercase(Locale.ROOT)
                val kind = when {
                    n.startsWith("rndis") || n.startsWith("usb") || n.startsWith("ncm") -> "Cáp USB"
                    n.startsWith("ap") || n.startsWith("swlan") || n.startsWith("softap") || n == "wlan1" || n == "wlan2" -> "Điểm phát Wi-Fi"
                    n.startsWith("wlan") -> "Wi-Fi"
                    n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("dummy") || n.startsWith("tun") -> continue
                    else -> ni.name
                }
                for (a in ni.inetAddresses) if (a is Inet4Address && !a.isLoopbackAddress) out += kind to (a.hostAddress ?: continue)
            }
        } catch (t: Throwable) { }
        return out
    }

    private fun showAddresses() {
        val port = portEdit.text.toString().toIntOrNull() ?: 2121
        val a = addresses()
        addrText.text = if (a.isEmpty()) "Chưa có mạng: bật Wi-Fi, Điểm phát hoặc cắm cáp USB chia sẻ."
            else a.joinToString("\n") { (k, ip) -> "$k:  $ip   cổng $port" }
        val on = server?.running == true
        statusText.text = if (on) "● Đang nhận ảnh. Nhập địa chỉ tương ứng với mạng đang dùng vào máy ảnh:" else "○ Đang tắt. Bấm ▶ để bắt đầu."
        statusText.setTextColor(if (on) Ui.accent else Ui.mute)
    }

    private fun toggle() {
        val s = server
        if (s != null && s.running) {
            s.stop(); server = null
            releaseLocks()
            startBtn.text = "▶ Bật nhận ảnh"
        } else {
            val port = portEdit.text.toString().toIntOrNull()?.coerceIn(1025, 65535) ?: 2121
            val user = userEdit.text.toString().trim().ifEmpty { "sony" }
            val pass = passEdit.text.toString().trim().ifEmpty { "sonylook" }
            getSharedPreferences("tether", MODE_PRIVATE).edit().putInt("port", port).putString("user", user).putString("pass", pass).apply()
            server = FtpServer(applicationContext, port, user, pass,
                onFile = { f -> runOnUiThread { received(f) } },
                onLog = { m -> runOnUiThread { addLog(m) } }).also { it.start() }
            acquireLocks()
            startBtn.text = "■ Dừng nhận ảnh"
        }
        startBtn.postDelayed({ showAddresses() }, 400)
    }

    private fun addLog(m: String) {
        val t = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        log.add(0, "$t  $m")
        while (log.size > 8) log.removeAt(log.size - 1)
        logText.text = log.joinToString("\n")
        showAddresses()
    }

    private fun received(f: TetherFile) {
        addThumb(f)
        updateCount()
        if (autoOpen && !f.raw) open(f.uri)
    }

    private fun updateCount() {
        val list = TetherStore.files
        countText.text = if (list.isEmpty()) "Chưa nhận ảnh nào. Chạm ảnh để mở chỉnh sửa."
        else {
            val last = list.last()
            "Đã nhận ${list.size} ảnh · mới nhất ${last.name} lúc " +
                SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(last.time)) +
                " (${"%.1f".format(last.size / 1048576.0)} MB). Chạm ảnh để chỉnh."
        }
    }

    private fun addThumb(f: TetherFile) {
        val iv = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Ui.field)
            setOnClickListener { open(f.uri) }
        }
        strip.addView(iv, 0, LinearLayout.LayoutParams(dp(88), dp(88)).apply { rightMargin = dp(6) })
        decoder.execute {
            val small = load(f.uri, 300)
            val big = if (f == TetherStore.files.lastOrNull()) load(f.uri, 1400) else null
            runOnUiThread {
                if (small != null) iv.setImageBitmap(small)
                if (big != null) preview.setImageBitmap(big)
            }
        }
    }

    private fun load(u: Uri, max: Int): Bitmap? = try {
        val head = Ui.readHead(this, u, 512 * 1024)
        val orient = PhotoInfoBuilder.build("", head).orientation
        Ui.decodeMax(this, u, max, orient)
    } catch (t: Throwable) { null }

    private fun open(u: Uri) {
        startActivity(Intent(this, EditActivity::class.java).setData(u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    private fun acquireLocks() {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "sonylook:tether").apply { acquire() }
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sonylook:tether").apply { acquire(4 * 60 * 60 * 1000L) }
        } catch (t: Throwable) { }
    }

    private fun releaseLocks() {
        try { wifiLock?.takeIf { it.isHeld }?.release() } catch (t: Throwable) { }
        try { wakeLock?.takeIf { it.isHeld }?.release() } catch (t: Throwable) { }
        wifiLock = null; wakeLock = null
    }

    override fun onResume() { super.onResume(); if (::addrText.isInitialized) showAddresses() }

    override fun onDestroy() {
        super.onDestroy()
        server?.stop(); server = null
        releaseLocks()
        decoder.shutdownNow()
    }
}
