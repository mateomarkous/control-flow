package ar.mateo.controlflow

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Base64
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * Prender la tele Samsung por Wi-Fi (el celular no tiene infrarrojo).
 *
 * Cómo funciona:
 *  - Las Smart TV Samsung publican su información en http://IP:8001/api/v2/ (nombre y MAC) mientras están prendidas.
 *  - Con la tele apagada, si tiene activado "Encender con dispositivo móvil", se despierta con un
 *    "paquete mágico" (Wake-on-LAN): 6 bytes 0xFF + la MAC repetida 16 veces, enviado por UDP a la red.
 *  - La primera vez hay que buscar la tele estando PRENDIDA, para guardar su IP y su MAC.
 */
object Tv {
    data class Found(val ip: String, val name: String, val mac: String, val on: Boolean = true)

    private lateinit var app: Context
    private val prefs by lazy { app.getSharedPreferences("tv", Context.MODE_PRIVATE) }

    /** Tele guardada (null = todavía no se configuró). */
    val saved = MutableStateFlow<Found?>(null)

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        val ip = prefs.getString("ip", null); val mac = prefs.getString("mac", null)
        if (!ip.isNullOrBlank() && !mac.isNullOrBlank()) saved.value = Found(ip, prefs.getString("name", "Tele Samsung") ?: "Tele Samsung", mac)
        // Los widgets se repintan (botón turquesa y estado) cuando cambia el estado de la tele
        AppScope.launch { isOn.collect { TvWidget.refreshAll(app); PowerWidget.refreshAll(app); BigWidget.refreshAll(app) } }
    }

    /** Vuelve a leer la tele guardada (después de restaurar una copia). */
    fun reload(ctx: Context) {
        init(ctx)
        val ip = prefs.getString("ip", null); val mac = prefs.getString("mac", null)
        saved.value = if (!ip.isNullOrBlank() && !mac.isNullOrBlank()) Found(ip, prefs.getString("name", "Tele Samsung") ?: "Tele Samsung", mac) else null
        isOn.value = null
    }

    fun save(f: Found) {
        prefs.edit().putString("ip", f.ip).putString("mac", f.mac).putString("name", f.name).apply()
        saved.value = f
    }

    fun forget() { prefs.edit().clear().apply(); saved.value = null; isOn.value = null }

    /** Normaliza una MAC a "AA:BB:CC:DD:EE:FF". Devuelve null si no es válida. */
    fun cleanMac(s: String): String? {
        val hex = s.uppercase().filter { it in "0123456789ABCDEF" }
        if (hex.length != 12) return null
        return hex.chunked(2).joinToString(":")
    }

    /** Pide la info a la tele (solo responde si está prendida). */
    suspend fun info(ip: String, timeoutMs: Int = 1500): Found? = withContext(Dispatchers.IO) {
        try {
            val u = URL("http://$ip:8001/api/v2/")
            val c = (wifi()?.openConnection(u) ?: u.openConnection()) as HttpURLConnection
            c.connectTimeout = timeoutMs; c.readTimeout = timeoutMs
            val body = c.inputStream.bufferedReader().use { it.readText() }
            c.disconnect()
            val j = JSONObject(body)
            val dev = j.optJSONObject("device")
            // si está por cable puede no informar la MAC: igual la devolvemos y se carga a mano
            val mac = cleanMac(dev?.optString("wifiMac").orEmpty()) ?: ""
            val name = (dev?.optString("name")?.takeIf { it.isNotBlank() } ?: j.optString("name", "Tele Samsung"))
                .removePrefix("[TV] ").ifBlank { "Tele Samsung" }
            val on = dev?.optString("PowerState", "on")?.lowercase() != "standby"
            Found(ip, name, mac, on)
        } catch (e: Exception) { null }
    }

    /** IPv4 del celular en el Wi-Fi (para saber qué red recorrer). */
    private fun myIp(): Inet4Address? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }
    } catch (e: Exception) { null }

    /** Busca teles Samsung: primero por SSDP (la tele "se anuncia"), si no, recorriendo la red puerto 8001. */
    suspend fun discover(): List<Found> = withContext(Dispatchers.IO) {
        val ips = linkedSetOf<String>()
        val lock = try {
            (app.getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("tv-ssdp").apply { acquire() }
        } catch (e: Exception) { null }
        try {
            DatagramSocket().use { s ->
                s.soTimeout = 600
                val sts = listOf("urn:samsung.com:device:RemoteControlReceiver:1", "urn:dial-multiscreen-org:service:dial:1")
                for (st in sts) {
                    val msg = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $st\r\n\r\n".toByteArray()
                    s.send(DatagramPacket(msg, msg.size, InetAddress.getByName("239.255.255.250"), 1900))
                }
                val end = System.currentTimeMillis() + 2500
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < end) {
                    try {
                        val p = DatagramPacket(buf, buf.size); s.receive(p)
                        p.address?.hostAddress?.let { ips.add(it) }
                    } catch (e: SocketTimeoutException) { }
                }
            }
        } catch (e: Exception) { } finally { try { lock?.release() } catch (e: Exception) { } }

        var found = coroutineScope { ips.map { async { info(it) } }.awaitAll().filterNotNull() }
        if (found.isEmpty()) {
            // recorrer la red: x.x.x.1 a x.x.x.254 buscando el puerto 8001 abierto
            val me = myIp()
            if (me != null) {
                val base = me.hostAddress!!.substringBeforeLast('.')
                val open = coroutineScope {
                    (1..254).map { n ->
                        async {
                            val ip = "$base.$n"
                            try { Socket().use { sk -> try { wifi()?.bindSocket(sk) } catch (e: Exception) { }; sk.connect(InetSocketAddress(ip, 8001), 350) }; ip } catch (e: Exception) { null }
                        }
                    }.awaitAll().filterNotNull()
                }
                found = coroutineScope { open.map { async { info(it) } }.awaitAll().filterNotNull() }
            }
        }
        found.distinctBy { it.mac.ifBlank { it.ip } }
    }

    /** Manda el paquete mágico varias veces, a todas las direcciones útiles. */
    suspend fun wake(tv: Found) = withContext(Dispatchers.IO) {
        val mac = tv.mac.split(':').map { it.toInt(16).toByte() }
        val packet = ByteArray(6) { 0xFF.toByte() } + List(16) { mac }.flatten().toByteArray()
        val targets = linkedSetOf("255.255.255.255", tv.ip.substringBeforeLast('.') + ".255", tv.ip)
        myIp()?.hostAddress?.substringBeforeLast('.')?.let { targets.add("$it.255") }
        DatagramSocket().use { s ->
            try { wifi()?.bindSocket(s) } catch (e: Exception) { }
            s.broadcast = true
            repeat(3) {
                for (t in targets) for (port in listOf(9, 7)) {
                    try { s.send(DatagramPacket(packet, packet.size, InetAddress.getByName(t), port)) } catch (e: Exception) { }
                }
                delay(150)
            }
        }
    }

    /** Red Wi-Fi (para que los paquetes no salgan por los datos móviles). */
    private fun wifi(): Network? = try {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        @Suppress("DEPRECATION")
        cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    } catch (e: Exception) { null }

    // ---------- Control remoto por red (WebSocket, como la app SmartThings) ----------
    // Las Samsung modernas, apagadas con el control, quedan "en reposo" con la red activa:
    // ahí no sirve el paquete mágico, hay que mandarles la tecla POWER.

    private fun token(): String? = prefs.getString("token", null)

    private fun trustAll(): SSLContext {
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        return SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), SecureRandom()) }
    }

    private class Ws(val sock: Socket) {
        val inp = BufferedInputStream(sock.getInputStream())
        val out = sock.getOutputStream()

        fun readFully(b: ByteArray) {
            var o = 0
            while (o < b.size) { val n = inp.read(b, o, b.size - o); if (n < 0) throw EOFException(); o += n }
        }

        fun readHeaders(): String {
            val sb = StringBuilder()
            while (!sb.endsWith("\r\n\r\n")) { val c = inp.read(); if (c < 0) break; sb.append(c.toChar()); if (sb.length > 8000) break }
            return sb.toString()
        }

        fun sendText(t: String) {
            val p = t.toByteArray()
            val mask = ByteArray(4).also { SecureRandom().nextBytes(it) }
            val bo = ByteArrayOutputStream()
            bo.write(0x81)
            if (p.size < 126) bo.write(0x80 or p.size)
            else { bo.write(0x80 or 126); bo.write((p.size shr 8) and 0xFF); bo.write(p.size and 0xFF) }
            bo.write(mask)
            for (i in p.indices) bo.write((p[i].toInt() xor mask[i % 4].toInt()) and 0xFF)
            out.write(bo.toByteArray()); out.flush()
        }

        /** Próximo mensaje de texto, o null si se cerró. */
        fun readText(): String? {
            while (true) {
                val b0 = inp.read(); if (b0 < 0) return null
                val b1 = inp.read(); if (b1 < 0) return null
                var len = (b1 and 0x7F).toLong()
                if (len == 126L) len = ((inp.read() shl 8) or inp.read()).toLong()
                else if (len == 127L) { len = 0L; repeat(8) { len = (len shl 8) or inp.read().toLong() } }
                val mk = if ((b1 and 0x80) != 0) ByteArray(4).also { readFully(it) } else null
                val data = ByteArray(len.toInt()); readFully(data)
                if (mk != null) for (i in data.indices) data[i] = (data[i].toInt() xor mk[i % 4].toInt()).toByte()
                when (b0 and 0x0F) { 1 -> return String(data); 8 -> return null }
            }
        }
    }

    private fun wsConnect(ip: String, secure: Boolean, timeoutMs: Int): Ws? {
        var raw: Socket? = null
        return try {
            val port = if (secure) 8002 else 8001
            raw = Socket()
            try { wifi()?.bindSocket(raw) } catch (e: Exception) { }
            raw.connect(InetSocketAddress(ip, port), timeoutMs)
            val sock: Socket = if (secure) (trustAll().socketFactory.createSocket(raw, ip, port, true) as SSLSocket).also { it.startHandshake() } else raw
            sock.soTimeout = timeoutMs
            val name = Base64.encodeToString("Control Flow".toByteArray(), Base64.NO_WRAP)
            var path = "/api/v2/channels/samsung.remote.control?name=$name"
            token()?.takeIf { it.isNotBlank() }?.let { path += "&token=$it" }
            val key = Base64.encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) }, Base64.NO_WRAP)
            val ws = Ws(sock)
            ws.out.write(("GET $path HTTP/1.1\r\nHost: $ip:$port\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray())
            ws.out.flush()
            if (!ws.readHeaders().startsWith("HTTP/1.1 101")) { sock.close(); null } else ws
        } catch (e: Exception) { try { raw?.close() } catch (x: Exception) { }; null }
    }

    /** Conecta, espera la autorización de la tele y (si se pide) manda una tecla. */
    private suspend fun remote(ip: String, key: String?, waitMs: Int): Boolean = withContext(Dispatchers.IO) {
        for (secure in listOf(true, false)) {
            val ws = wsConnect(ip, secure, 1500) ?: continue
            try {
                ws.sock.soTimeout = waitMs
                val ev = ws.readText() ?: continue
                val j = JSONObject(ev)
                if (j.optString("event") != "ms.channel.connect") continue
                j.optJSONObject("data")?.optString("token")?.takeIf { it.isNotBlank() }?.let { prefs.edit().putString("token", it).apply() }
                if (key != null) {
                    ws.sendText("{\"method\":\"ms.remote.control\",\"params\":{\"Cmd\":\"Click\",\"DataOfCmd\":\"$key\",\"Option\":\"false\",\"TypeOfRemote\":\"SendRemoteKey\"}}")
                    delay(400)
                }
                return@withContext true
            } catch (e: Exception) {
            } finally { try { ws.sock.close() } catch (e: Exception) { } }
        }
        false
    }

    /**
     * Al prenderse, la Samsung abre su barra de inicio (Smart Hub) y la deja abierta.
     * Si está activado, después de prenderla le mandamos «Volver» (varias veces) para cerrarla
     * y que quede la imagen del deco.
     */
    var closeHome: Boolean
        get() = prefs.getBoolean("close_home", true)
        set(v) { prefs.edit().putBoolean("close_home", v).apply() }

    /** Hasta cuándo puede seguir a la vista el inicio de la tele (0 = no la prendimos recién). */
    @Volatile private var homeUntil = 0L
    @Volatile private var closeJob: Job? = null

    /** Manda «Volver» a la tele; si todavía no acepta órdenes (recién arranca), insiste unos segundos. */
    private suspend fun sendReturn(ip: String, tries: Int): Boolean {
        repeat(tries) { i ->
            if (i > 0) delay(1200)
            if (remote(ip, "KEY_RETURN", 3000)) return true
        }
        return false
    }

    /** El inicio puede tardar en aparecer: se manda «Volver» a los 4, 8 y 13 segundos, no una sola vez. */
    private fun closeHomeLater(ip: String) {
        if (!closeHome) return
        val t0 = System.currentTimeMillis()
        homeUntil = t0 + 40_000
        closeJob?.cancel()
        closeJob = AppScope.launch {
            for (at in listOf(4000L, 8000L, 13000L)) {
                delay((t0 + at - System.currentTimeMillis()).coerceAtLeast(0))
                sendReturn(ip, 3)
            }
        }
    }

    /** Cierra ya el inicio de la tele si se prendió hace poco (lo usa el botón flow antes de abrir Flow). */
    suspend fun closeHomeNow() {
        if (System.currentTimeMillis() >= homeUntil) return
        homeUntil = 0; closeJob?.cancel()
        saved.value?.let { sendReturn(it.ip, 1); delay(500) }
    }

    /**
     * Se tocó un botón del control. «Atrás», con la tele recién prendida, también va a la tele, porque su
     * inicio tapa al deco. Cualquier otro botón corta los «Volver» automáticos, para no pisar lo que hacés.
     */
    fun userKey(back: Boolean, first: Boolean) {
        if (System.currentTimeMillis() >= homeUntil) return
        closeJob?.cancel()
        if (!back) { homeUntil = 0; return }
        if (first) saved.value?.let { tv -> AppScope.launch { sendReturn(tv.ip, 1) } }
    }

    /** Vincular con la tele PRENDIDA: la tele muestra un cartel y hay que elegir «Permitir». */
    suspend fun pair(ip: String): Boolean = remote(ip, null, 30000)

    /** Si la tele cambió de IP (el router se la reasignó), la busca por su MAC y actualiza la guardada. */
    private var lastRelocate = 0L
    suspend fun relocate(): Boolean {
        val tv = saved.value ?: return false
        if (System.currentTimeMillis() - lastRelocate < 30_000) return false
        lastRelocate = System.currentTimeMillis()
        val f = discover().firstOrNull { it.mac.equals(tv.mac, ignoreCase = true) } ?: return false
        if (f.ip == tv.ip) return false
        save(tv.copy(ip = f.ip))
        return true
    }
    private var misses = 0

    /** ¿La tele está prendida? (se actualiza mientras la app está abierta). null = no se sabe. */
    val isOn = MutableStateFlow<Boolean?>(null)

    /** Consulta rápida del estado (prendida / en reposo o apagada). */
    suspend fun refresh(): Boolean? {
        val tv = saved.value ?: return null.also { isOn.value = null }
        var r = info(tv.ip, 900)
        if (r == null) { misses++; if (misses % 6 == 0 && relocate()) r = info(saved.value!!.ip, 900) } else misses = 0
        val on = r != null && r.on
        isOn.value = on
        return on
    }

    /** Apaga la tele con la tecla POWER por red. Devuelve true si dejó de estar prendida. */
    suspend fun powerOff(): Boolean {
        homeUntil = 0; closeJob?.cancel()
        var tv = saved.value ?: return false
        val log = mutableListOf<String>()
        try {
            var now = info(tv.ip, 1000)
            if (now == null && relocate()) { tv = saved.value!!; now = info(tv.ip, 1000); log.add("nueva IP ${tv.ip}") }
            if (now == null || !now.on) { log.add("ya estaba apagada"); isOn.value = false; return true }
            if (!remote(tv.ip, "KEY_POWER", 4000)) { log.add("no aceptó la tecla POWER (¿falta vincular?)"); return false }
            log.add("mandé POWER")
            repeat(8) {
                delay(800)
                val r = info(tv.ip, 700)
                if (r == null || !r.on) { log.add("se apagó"); isOn.value = false; return true }
            }
            log.add("sigue prendida")
            return false
        } finally { lastLog = log.joinToString(" → ") }
    }

    /** Lo que pasó en el último intento (para mostrar en la configuración). */
    var lastLog = ""
        private set

    /**
     * Prende la tele y espera a que responda (hasta ~15 s).
     *  - Si está en reposo con la red activa → tecla POWER por red.
     *  - [wasOff]: recién vimos que estaba apagada (si ahora está prendida, la prendió el deco).
     *  - Si no responde → paquete mágico (Wake-on-LAN) y, si despierta en reposo, tecla POWER.
     */
    suspend fun powerOn(wasOff: Boolean = false): Boolean {
        var tv = saved.value ?: return false
        val log = mutableListOf<String>()
        try {
            val now = info(tv.ip, 1000)
            if (now != null && now.on) {
                log.add("ya estaba prendida"); isOn.value = true
                // la prendió el deco por el cable HDMI un segundo antes: el inicio de la tele aparece igual
                if (wasOff) closeHomeLater(tv.ip)
                return true
            }
            var keySent = false
            if (now != null) {
                log.add("en reposo con red")
                keySent = remote(tv.ip, "KEY_POWER", 4000)
                log.add(if (keySent) "mandé POWER" else "no aceptó la tecla POWER")
            } else {
                log.add("no responde por red: mandé Wake-on-LAN")
                wake(tv)
            }
            repeat(15) { i ->
                delay(1000)
                val r = info(tv.ip, 800)
                if (r != null && r.on) { log.add("prendió"); isOn.value = true; closeHomeLater(tv.ip); return true }
                if (r != null && (!keySent || i % 4 == 3)) {
                    log.add("responde en reposo: mandé POWER")
                    keySent = remote(tv.ip, "KEY_POWER", 4000) || keySent
                }
                if (r == null && i % 3 == 2) wake(tv)
                if (r == null && i == 3 && relocate()) { tv = saved.value!!; log.add("nueva IP ${tv.ip}") }
            }
            log.add("no prendió")
            return false
        } finally { lastLog = log.joinToString(" → ") }
    }
}
