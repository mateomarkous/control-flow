package ar.mateo.controlflow

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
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
    }

    fun save(f: Found) {
        prefs.edit().putString("ip", f.ip).putString("mac", f.mac).putString("name", f.name).apply()
        saved.value = f
    }

    fun forget() { prefs.edit().clear().apply(); saved.value = null }

    /** Normaliza una MAC a "AA:BB:CC:DD:EE:FF". Devuelve null si no es válida. */
    fun cleanMac(s: String): String? {
        val hex = s.uppercase().filter { it in "0123456789ABCDEF" }
        if (hex.length != 12) return null
        return hex.chunked(2).joinToString(":")
    }

    /** Pide la info a la tele (solo responde si está prendida). */
    suspend fun info(ip: String, timeoutMs: Int = 1500): Found? = withContext(Dispatchers.IO) {
        try {
            val c = URL("http://$ip:8001/api/v2/").openConnection() as HttpURLConnection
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
                            try { Socket().use { it.connect(InetSocketAddress(ip, 8001), 350) }; ip } catch (e: Exception) { null }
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
            s.broadcast = true
            repeat(3) {
                for (t in targets) for (port in listOf(9, 7)) {
                    try { s.send(DatagramPacket(packet, packet.size, InetAddress.getByName(t), port)) } catch (e: Exception) { }
                }
                delay(150)
            }
        }
    }

    /**
     * Prende la tele y espera a que responda (hasta ~12 s).
     * Devuelve true si la tele contestó prendida, false si no respondió.
     */
    suspend fun powerOn(): Boolean {
        val tv = saved.value ?: return false
        val now = info(tv.ip, 800)
        if (now != null && now.on) return true   // ya estaba prendida
        wake(tv)
        repeat(12) {
            delay(1000)
            if (it % 3 == 2) wake(tv)
            val r = info(tv.ip, 800)
            if (r != null && r.on) return true
        }
        return false
    }
}
