package ar.mateo.controlflow

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Date
import javax.net.ssl.SSLContext
import kotlin.concurrent.thread

/** Client certificate: created once and kept in the app's private storage. The box remembers it after pairing. */
object CertStore {
    private const val ALIAS = "client"
    val PASS = "controlflow".toCharArray()

    @Synchronized
    fun load(ctx: Context): KeyStore {
        val f = File(ctx.filesDir, "client.p12")
        val ks = KeyStore.getInstance("PKCS12")
        if (f.exists()) {
            try {
                f.inputStream().use { ks.load(it, PASS) }
                return ks
            } catch (_: Exception) {
                f.delete()
            }
        }
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        val name = X500Name("CN=atvremote/ControlFlow")
        val now = Date(System.currentTimeMillis() - 86_400_000L)
        val until = Date(now.time + 20L * 365 * 86_400_000L)
        val holder = JcaX509v3CertificateBuilder(name, BigInteger.valueOf(System.currentTimeMillis()), now, until, name, kp.public)
            .build(JcaContentSignerBuilder("SHA256WithRSA").build(kp.private))
        val cert = JcaX509CertificateConverter().getCertificate(holder)
        ks.load(null, null)
        ks.setKeyEntry(ALIAS, kp.private, PASS, arrayOf(cert))
        f.outputStream().use { ks.store(it, PASS) }
        return ks
    }

    fun cert(ks: KeyStore) = ks.getCertificate(ALIAS) as X509Certificate
}

/** App-wide controller: remembers the box, keeps the session and exposes the connection state. */
object Ctl {
    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    val conn = MutableStateFlow<Conn>(Conn.Idle)
    /** Package of the app currently on the TV (reported by the box), e.g. "com.netflix.ninja". */
    val currentApp = MutableStateFlow<String?>(null)
    /** ¿El deco está prendido? (lo informa el propio deco). null = no se sabe. */
    val boxOn = MutableStateFlow<Boolean?>(null)
    private var session: RemoteSession? = null
    private var foreground = false
    private var pairing: Pairing? = null

    @Volatile private var ssl: SSLContext? = null
    @Volatile private var keyStore: KeyStore? = null

    fun init(ctx: Context) { if (!::app.isInitialized) { app = ctx.applicationContext; loadShortcuts() } }

    private val prefs get() = app.getSharedPreferences("cfg", Context.MODE_PRIVATE)
    var host: String?
        get() = prefs.getString("host", null)
        set(v) { prefs.edit().putString("host", v).apply() }
    var boxName: String?
        get() = prefs.getString("name", null)
        set(v) { prefs.edit().putString("name", v).apply() }

    @Synchronized
    private fun sslContext(): SSLContext {
        ssl?.let { return it }
        val ks = CertStore.load(app)
        keyStore = ks
        return Tls.context(ks, CertStore.PASS).also { ssl = it }
    }

    val isForeground get() = foreground
    // Mantener o reintentar la conexión solo con la app abierta, o hasta 30 s después de usar
    // la notificación, un widget o un acceso rápido. Con la app cerrada no queda nada andando.
    private fun keepAlive() = foreground || System.currentTimeMillis() - lastRemoteUse < 30_000

    fun onStart() { foreground = true; if (conn.value != Conn.Connected && conn.value != Conn.Connecting) connect() }
    fun onStop() { foreground = false; releaseLater() }

    /** Conecta (si hace falta) y espera hasta [timeoutMs] a que quede conectado. */
    suspend fun ensureConnected(timeoutMs: Long): Boolean {
        if (host == null) return false
        if (conn.value == Conn.Connected) return true
        if (conn.value != Conn.Connecting) connect()
        return withTimeoutOrNull(timeoutMs) { conn.first { it == Conn.Connected } } != null
    }

    /** Después de usarlo desde el widget o un acceso rápido, corta la conexión si nadie la necesita. */
    @Volatile private var lastRemoteUse = 0L
    fun releaseLater() {
        lastRemoteUse = System.currentTimeMillis()
        main.postDelayed({ if (!keepAlive() && System.currentTimeMillis() - lastRemoteUse >= 29_000) disconnect() }, 30_000)
    }

    // ---- Reconexión automática: si el router le cambió la IP al deco, lo busca de nuevo por la red ----
    @Volatile private var fails = 0
    @Volatile private var relocating = false
    @Volatile private var lastRelocate = 0L

    private fun relocate() {
        if (relocating || System.currentTimeMillis() - lastRelocate < 45_000) return
        relocating = true; lastRelocate = System.currentTimeMillis()
        main.post {
            val d = try { Discovery(app) } catch (_: Exception) { relocating = false; return@post }
            d.start()
            main.postDelayed({
                val list = d.devices.value
                d.stop(); relocating = false
                val name = boxName
                val found = list.firstOrNull { name != null && it.name == name } ?: list.singleOrNull()
                if (found != null && found.host != host) {
                    host = found.host; fails = 0
                    connect()
                }
            }, 6000)
        }
    }

    fun connect() {
        val h = host ?: return
        session?.close()
        val s = RemoteSession(h, { sslContext() }, { st ->
            conn.value = st
            if (st == Conn.Connected) {
                fails = 0
                // Lo que se apretó mientras se conectaba se manda ahora, en orden (antes solo quedaba lo último)
                val now = System.currentTimeMillis()
                val list = synchronized(pending) { val l = pending.filter { now - it.second < 10_000 }; pending.clear(); l }
                list.forEachIndexed { i, (a, _) -> main.postDelayed(a, 400L + i * 150L) }
            }
            if (st is Conn.Error) {
                fails++
                if (fails >= 2) relocate()
                if (keepAlive()) main.postDelayed({ if (keepAlive() && conn.value is Conn.Error) connect() }, 2500)
            }
        }, { pkg ->
            currentApp.value = pkg; appReports.value++
            if (flowOnScreen() && !flowReported) flowReported = true
        }, { on -> boxOn.value = on })
        session = s
        s.start()
    }

    fun disconnect() {
        session?.close(); session = null
        conn.value = Conn.Idle
    }

    /** Acciones apretadas sin conexión (hasta 12, valen 10 s): se mandan en orden al conectar. */
    private val pending = ArrayList<Pair<() -> Unit, Long>>()

    /** Si no hay conexión, conecta y deja la acción esperando para mandarla apenas conecte. */
    private fun whenConnected(action: () -> Unit): RemoteSession? {
        val s = session
        if (s != null && conn.value == Conn.Connected) return s
        synchronized(pending) {
            val now = System.currentTimeMillis()
            pending.removeAll { now - it.second >= 10_000 }
            if (pending.size >= 12) pending.removeAt(0)
            pending.add(action to now)
        }
        if (conn.value != Conn.Connecting) connect()
        return null
    }

    fun key(code: Int, direction: Int = 3) {
        if (code !in VOLUME_KEYS) {
            flowJob?.cancel() // si tocás otro botón, la apertura de Flow en curso no te pisa
            Tv.userKey(back = code == 4, first = direction != 2)
        }
        if (direction != 3) { // mantener apretado: solo con conexión activa
            val s = session
            if (s == null || conn.value != Conn.Connected) { if (conn.value != Conn.Connecting) connect(); return }
            s.key(code, direction); return
        }
        whenConnected { key(code, direction) }?.key(code, direction)
    }

    fun openApp(link: String) {
        flowJob?.cancel()
        whenConnected { openApp(link) }?.openApp(link)
    }

    fun sendText(text: String, letterByLetter: Boolean = false) {
        whenConnected { sendText(text, letterByLetter) }?.sendText(text, letterByLetter)
    }

    // ---- Botón flow y Play/Pausa: formas de mandarlos (se eligen probando en «Probar con Flow»)
    data class FlowWay(val label: String, val detail: String, val links: List<String> = emptyList(), val key: Int = 0)
    private const val FLOW_STB = "ar.com.flow.androidtv_stb"
    private const val FLOW_ATV = "ar.com.flow.androidtv"
    private fun leanback(pkg: String) =
        "intent:#Intent;action=android.intent.action.MAIN;category=android.intent.category.LEANBACK_LAUNCHER;launchFlags=0x10200000;package=$pkg;end"
    val flowWays = listOf(
        FlowWay("Forma 1", "App Flow Box (intent, la de la v23)", listOf(leanback(FLOW_STB), "android-app://$FLOW_STB")),
        FlowWay("Forma 2", "App Flow Box (market://launch)", listOf("market://launch?id=$FLOW_STB")),
        FlowWay("Forma 3", "App Flow Android TV (market://launch)", listOf("market://launch?id=$FLOW_ATV")),
        FlowWay("Forma 4", "App Flow Android TV (intent)", listOf(leanback(FLOW_ATV), "android-app://$FLOW_ATV")),
        FlowWay("Forma 5", "Tecla TV (170)", key = 170),
        FlowWay("Forma 6", "Tecla Ventana / TV en vivo (171)", key = 171),
        FlowWay("Forma 7", "Tecla de app encontrada probando (abajo)", key = -1),
        FlowWay("Forma 8", "Inicio y abrir la primera app favorita (Flow)", key = -2),
    )

    /** Teclas que los controles de operadores usan para sus botones de app (se prueban una por una). */
    val appKeyCandidates = listOf(
        312 to "App destacada 1", 313 to "App destacada 2", 314 to "App destacada 3", 315 to "App destacada 4",
        289 to "App de video 1", 290 to "App de video 2", 291 to "App de video 3", 292 to "App de video 4",
        293 to "App de video 5", 294 to "App de video 6", 295 to "App de video 7", 296 to "App de video 8",
        316 to "App demo 1", 317 to "App demo 2", 318 to "App demo 3", 319 to "App demo 4",
        183 to "Rojo", 184 to "Verde", 185 to "Amarillo", 186 to "Azul",
        131 to "F1", 132 to "F2", 133 to "F3", 134 to "F4", 135 to "F5", 136 to "F6",
        137 to "F7", 138 to "F8", 139 to "F9", 140 to "F10", 141 to "F11", 142 to "F12",
        188 to "Botón 1", 189 to "Botón 2", 190 to "Botón 3", 191 to "Botón 4",
        173 to "DVR", 174 to "Favoritos", 284 to "Todas las apps", 82 to "Menú",
    )
    var flowKey: Int
        get() = prefs.getInt("flow_key", 0)
        set(v) { prefs.edit().putInt("flow_key", v).apply() }
    var flowWay: Int
        // Por defecto la Forma 8: es la única que abre Flow en el deco de Telecom
        get() = prefs.getInt("flow_way2", 7).coerceIn(0, flowWays.size - 1)
        set(v) { prefs.edit().putInt("flow_way2", v).apply() }

    fun sendFlowWay(i: Int) {
        val w = flowWays[i]
        whenConnected { sendFlowWay(i) } ?: return
        if (w.key == -1) { if (flowKey > 0) key(flowKey); return }
        if (w.key == -2) {
            launchFlowFromHome()
            return
        }
        if (w.key > 0) { key(w.key); return }
        thread { for ((n, l) in w.links.withIndex()) { if (n > 0) Thread.sleep(500); session?.openApp(l) } }
    }

    private val VOLUME_KEYS = setOf(24, 25, 164)
    /** Cuenta los avisos de «app en pantalla» del deco: sirve para saber si llegó uno nuevo. */
    private val appReports = MutableStateFlow(0)
    /** true si alguna vez el deco avisó «Flow está en pantalla» (sin eso no se puede confirmar que abrió). */
    private var flowReported: Boolean
        get() = prefs.getBoolean("flow_reported", false)
        set(v) { prefs.edit().putBoolean("flow_reported", v).apply() }
    @Volatile private var flowJob: Job? = null
    /** Paquete de la pantalla de Inicio del deco, aprendido la última vez que se apretó Inicio desde acá. */
    @Volatile private var homePkg: String? = null
    private fun isHome(pkg: String?) = pkg != null && (pkg == homePkg || pkg.contains("launcher", ignoreCase = true))

    /**
     * Forma 8: Inicio, todo a la izquierda de «Apps favoritas» y OK en la primera (Flow).
     * En vez de esperar un tiempo fijo, espera a que el deco avise que llegó a Inicio, y después
     * confirma que se abrió Flow; si se quedó en otro lado, lo intenta de nuevo (hasta 3 veces).
     * Si el deco no avisa qué hay en pantalla, no repite: podría sacarte de Flow ya abierto.
     */
    @Synchronized
    private fun launchFlowFromHome() {
        if (flowJob?.isActive == true) return // tocarlo dos veces mezclaba las dos secuencias
        flowJob = AppScope.launch(Dispatchers.IO) {
            val aviso = if (foreground) Aviso.mostrar("Abriendo Flow…", Aviso.Tipo.Espera) else -1L
            try {
                Tv.closeHomeNow() // recién prendida, la tele puede tener su propio inicio tapando al deco
                if (boxOn.value == false) { session?.key(224); delay(3000) } // deco dormido: despertarlo primero
                for (intento in 0 until 3) {
                    val wasHome = isHome(currentApp.value)
                    val before = appReports.value
                    session?.key(3) // HOME
                    val reported = withTimeoutOrNull(if (wasHome) 1200L else 4000L) { appReports.first { it != before } } != null
                    val now = currentApp.value
                    if (reported && now != null && !flowOnScreen()) homePkg = now
                    val knowsHome = isHome(now)
                    delay(if (wasHome && !reported) 300L else 1000L)
                    // alcanza para volver a la primera aunque Inicio haya quedado parado en la octava app
                    repeat(8) { session?.key(21); delay(120) }
                    delay(300)
                    session?.key(23) // OK
                    if (!knowsHome) return@launch // no hay forma de confirmar
                    if (withTimeoutOrNull(8000L) { currentApp.first { flowOnScreen() } } != null) return@launch
                    if (!flowReported) return@launch // este deco nunca avisó de Flow: no repetir a ciegas
                }
                Scenes.toast(app, "No pude abrir Flow. Fijate que sea la primera de «Apps favoritas» en el Inicio del deco.")
            } finally { Aviso.ocultar(aviso) }
        }
    }

    /** Botón flow: usa la forma elegida (por defecto la 8). */
    fun openFlow() = sendFlowWay(flowWay)

    /** 0 = Play 126 / Pausa 127 · 1 = los dos mandan Play/Pausa (85) · 2 = los dos mandan OK (23) */
    var mediaMode: Int
        get() = prefs.getInt("media_mode", 0).coerceIn(0, 2)
        set(v) { prefs.edit().putInt("media_mode", v).apply() }
    fun playKey(mode: Int = mediaMode) = when (mode) { 1 -> 85; 2 -> 23; else -> 126 }
    fun pauseKey(mode: Int = mediaMode) = when (mode) { 1 -> 85; 2 -> 23; else -> 127 }

    /** true si la app en pantalla es Flow (el deco la informa al cambiar de app). */
    /** true si el deco avisó que hay un campo de texto de Android (el texto va de una y Enter busca). */
    fun imeActive(): Boolean = session?.imeSeen == true

    fun flowOnScreen(): Boolean = currentApp.value?.startsWith("ar.com.flow") == true

    /** Play/Pausa del control: en Flow, que ignora las teclas de Play y Pausa, manda OK (pausa y sigue). */
    fun play() = key(if (flowOnScreen()) 23 else playKey())
    fun pause() = key(if (flowOnScreen()) 23 else pauseKey())

    // ---- Teclado de Flow: Flow no acepta letras; el control mueve el cursor por su teclado en pantalla.
    // Grilla de 6 columnas (desde la «a»): a b c d e f / g h i j k l / m n ñ o p q / r s t u v w /
    // x y z 1 2 3 / 4 5 6 7 8 9 / 0 [borrar todo] [espacio] [borrar]
    private const val FLOW_GRID = "abcdefghijklmnñopqrstuvwxyz123456789"
    private fun flowCell(c: Char): Pair<Int, Int>? {
        if (c == '0') return 6 to 0
        val i = FLOW_GRID.indexOf(c)
        return if (i < 0) null else (i / 6) to (i % 6)
    }

    /**
     * Escribe [text] en el teclado de Flow. Supone el cursor en la «a» y al terminar lo deja de nuevo en la «a»,
     * así se puede mandar otra palabra. El espacio se alcanza por la columna de la izquierda (0 → → espacio).
     */
    @Volatile private var flowTyping = 0
    /** Corta una escritura en Flow que esté en curso (al cerrar el teclado o mandar otra). */
    fun stopFlowTyping() { flowTyping++ }

    fun typeInFlow(text: String) {
        whenConnected { typeInFlow(text) } ?: return
        val gen = ++flowTyping
        val plain = java.text.Normalizer.normalize(text.lowercase().replace('ñ', '\u0001'), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace('\u0001', 'ñ')
        thread {
            var r = 0; var c = 0
            // Flow tarda en reaccionar (sobre todo después de cada letra, que actualiza resultados):
            // con teclas muy seguidas se comía algunas y las letras salían corridas.
            fun press(code: Int, n: Int = 1) = repeat(n) { if (gen == flowTyping) { session?.key(code); Thread.sleep(450) } }
            fun moveTo(tr: Int, tc: Int) {
                // fila de abajo: entrar y salir siempre por la columna 0 (una flecha de más a la izquierda
                // no hace nada en la columna 0 y corrige si se perdió alguna)
                if ((r == 6 || tr == 6) && c > 0) { press(21, c + 1); c = 0 }
                if (tr < r) press(19, r - tr)
                else if (tr > r) press(20, tr - r)
                r = tr
                if (tc == 0 && c > 0) press(21, c + 1)
                else if (tc < c) press(21, c - tc) else if (tc > c) press(22, tc - c)
                c = tc
            }
            Thread.sleep(300)
            for (ch in plain) {
                if (gen != flowTyping) return@thread
                val cell = if (ch == ' ') 6 to 2 else flowCell(ch) ?: continue
                moveTo(cell.first, cell.second)
                if (gen != flowTyping) return@thread
                session?.key(23) // OK
                // Flow actualiza la búsqueda con cada letra y mientras tanto se come la próxima flecha
                Thread.sleep(1500)
            }
            moveTo(0, 0) // vuelve a la «a»
        }
    }

    // ---- Teclado: modo rápido (todo el texto de una, sirve en YouTube) o letra por letra
    // (necesario en la búsqueda de Flow, que no usa el teclado de Android y no avisa al control).
    /** true si el deco avisó hace poco que hay un campo de texto abierto (búsqueda con teclado de Android). */
    fun imeFresh(): Boolean {
        val at = session?.imeAt ?: 0L
        return at > 0 && System.currentTimeMillis() - at < 5 * 60_000
    }

    private fun letterApps(): Set<String> = prefs.getStringSet("letter_apps", emptySet()) ?: emptySet()

    /** Modo sugerido: letra por letra si la tele no avisó de un campo de texto, si es Flow o si esa app ya lo necesitó. */
    fun suggestLetterByLetter(): Boolean {
        // Por defecto, modo rápido (como en la v22, que anda bien en YouTube).
        if (!imeFresh()) return false
        val pkg = currentApp.value ?: return false
        return pkg in letterApps()
    }

    /** Recuerda la elección para la app en pantalla (solo si sabemos con certeza cuál es). */
    fun rememberLetterByLetter(on: Boolean) {
        if (!imeFresh()) return
        val pkg = currentApp.value ?: return
        val set = letterApps().toMutableSet()
        if (on) set.add(pkg) else set.remove(pkg)
        prefs.edit().putStringSet("letter_apps", set).apply()
    }

    // ---- Shortcuts (app buttons the user can add, rename, reassign and reorder) ----
    data class Shortcut(val name: String, val link: String, val color: Int, val pkg: String? = null) {
        fun packageName(): String? = pkg ?: Ctl.pkgOf(link)
    }

    private val defaultShortcuts = listOf(
        Shortcut("NETFLIX", "netflix://", 0),
        Shortcut("YouTube", "https://www.youtube.com", 1),
        Shortcut("prime video", "https://app.primevideo.com", 2),
        Shortcut("Disney+", "https://www.disneyplus.com", 3),
    )
    val shortcuts = MutableStateFlow<List<Shortcut>>(emptyList())

    fun loadShortcuts() {
        val raw = prefs.getString("shortcuts", null)
        shortcuts.value = if (raw == null) defaultShortcuts else try {
            kotlinx.serialization.json.Json.parseToJsonElement(raw).let { it as kotlinx.serialization.json.JsonArray }.map { e ->
                val o = e as kotlinx.serialization.json.JsonObject
                fun str(k: String) = (o[k] as kotlinx.serialization.json.JsonPrimitive).content
                Shortcut(str("name"), str("link"), str("color").toInt(), (o["pkg"] as? kotlinx.serialization.json.JsonPrimitive)?.content)
            }
        } catch (_: Exception) { defaultShortcuts }
    }

    fun saveShortcuts(list: List<Shortcut>) {
        shortcuts.value = list
        val arr = kotlinx.serialization.json.JsonArray(list.map {
            kotlinx.serialization.json.buildJsonObject {
                put("name", kotlinx.serialization.json.JsonPrimitive(it.name))
                put("link", kotlinx.serialization.json.JsonPrimitive(it.link))
                put("color", kotlinx.serialization.json.JsonPrimitive(it.color.toString()))
                it.pkg?.let { p -> put("pkg", kotlinx.serialization.json.JsonPrimitive(p)) }
            }
        })
        prefs.edit().putString("shortcuts", arr.toString()).apply()
    }

    /** Package name inside a launch link, if the link points to an installed app (not a web link). */
    fun pkgOf(link: String): String? = when {
        link.startsWith("market://launch?id=") -> link.removePrefix("market://launch?id=").substringBefore('&')
        link.startsWith("android-app://") -> link.removePrefix("android-app://").substringBefore('/')
        link.startsWith("intent:") -> Regex("package=([^;]+)").find(link)?.groupValues?.get(1)
        else -> null
    }

    private fun launchVariants(pkg: String) = listOf(
        "market://launch?id=$pkg",
        "android-app://$pkg",
        "intent:#Intent;action=android.intent.action.MAIN;category=android.intent.category.LEANBACK_LAUNCHER;launchFlags=0x10000000;package=$pkg;end",
        "intent:#Intent;action=android.intent.action.MAIN;category=android.intent.category.LAUNCHER;launchFlags=0x10000000;package=$pkg;end",
    )

    /** Links some apps accept to be opened (the box opens links, not package names). */
    val knownLinks = mapOf(
        "com.cbs.ca" to listOf("https://www.paramountplus.com/ca/", "https://www.paramountplus.com", "paramountplus://"),
        "com.cbs.ott" to listOf("https://www.paramountplus.com", "paramountplus://"),
        "com.wbd.stream" to listOf("https://play.hbomax.com", "https://www.hbomax.com", "https://play.max.com", "hbomax://"),
        "com.hbo.hbonow" to listOf("https://play.hbomax.com", "https://www.hbomax.com", "hbomax://"),
        "com.spotify.tv.android" to listOf("spotify://", "https://open.spotify.com"),
        "com.apple.atve.androidtv.appletv" to listOf("https://tv.apple.com"),
        "com.netflix.ninja" to listOf("netflix://", "https://www.netflix.com/title"),
        "com.google.android.youtube.tv" to listOf("https://www.youtube.com"),
        "com.amazon.amazonvideo.livingroom" to listOf("https://app.primevideo.com"),
        "com.disney.disneyplus" to listOf("https://www.disneyplus.com"),
    )

    fun defaultLinkFor(pkg: String) = knownLinks[pkg]?.first() ?: "market://launch?id=$pkg"

    /** Sends a link and reports whether the app [pkg] ended up on screen (null = can't verify). */
    fun testLaunch(link: String, pkg: String?, cb: (Boolean?) -> Unit) {
        if (conn.value != Conn.Connected) { main.post { cb(false) }; return }
        thread {
            openApp(link)
            if (pkg == null) { main.post { cb(null) }; return@thread }
            for (i in 0 until 16) { Thread.sleep(250); if (currentApp.value == pkg) { main.post { cb(true) }; return@thread } }
            main.post { cb(false) }
        }
    }

    @Volatile private var launching = false

    /**
     * Opens a shortcut. For installed apps it tries several launch formats and checks with the box
     * (which reports the app on screen) which one worked; the working one is remembered.
     */
    fun openShortcut(index: Int) {
        val sc = shortcuts.value.getOrNull(index) ?: return
        val pkg = sc.packageName()
        if (pkg == null) { openApp(sc.link); return }
        if (conn.value != Conn.Connected) { openApp(sc.link); return }
        if (launching) return
        launching = true
        thread {
            try {
                val candidates = (listOf(sc.link) + (knownLinks[pkg] ?: emptyList()) + launchVariants(pkg)).distinct()
                for (link in candidates) {
                    openApp(link)
                    for (i in 0 until 14) { // ~3.5 s
                        Thread.sleep(250)
                        if (currentApp.value == pkg) {
                            if (link != sc.link) {
                                val l = shortcuts.value.toMutableList()
                                val j = l.indexOfFirst { it.name == sc.name && it.link == sc.link }
                                if (j >= 0) { l[j] = sc.copy(link = link, pkg = pkg); main.post { saveShortcuts(l) } }
                            }
                            return@thread
                        }
                    }
                }
                main.post { Scenes.toast(app, "No pude abrir ${sc.name}. Mantené apretado el botón para probar otro link.") }
            } finally { launching = false }
        }
    }

    // ---- Pairing ----
    fun startPairing(h: String, cb: (String?) -> Unit) {
        disconnect()
        thread {
            val err = try {
                pairing?.close()
                val ctx = sslContext()
                val p = Pairing(h, ctx, CertStore.cert(keyStore!!))
                p.start()
                pairing = p
                null
            } catch (e: Exception) {
                "No pude conectarme al deco ($h): ${e.message ?: e.javaClass.simpleName}"
            }
            main.post { cb(err) }
        }
    }

    /** cb(null) = OK; otherwise error message. */
    fun finishPairing(h: String, name: String?, code: String, cb: (String?) -> Unit) {
        thread {
            val err = try {
                val p = pairing ?: throw IllegalStateException("Se perdió la vinculación, empezá de nuevo")
                if (p.finish(code)) {
                    pairing = null
                    host = h; boxName = name
                    null
                } else "Ese código no coincide. Revisalo en la tele."
            } catch (e: Exception) {
                pairing?.close(); pairing = null
                e.message ?: "Error al vincular"
            }
            main.post { cb(err); if (err == null && foreground) connect() }
        }
    }

    fun cancelPairing() { pairing?.close(); pairing = null }

    /** Después de restaurar una copia: vuelve a leer todo (certificado, deco y botones) y reconecta. */
    fun reloadAfterRestore() {
        synchronized(this) { ssl = null; keyStore = null }
        loadShortcuts()
        disconnect()
        fails = 0
        if (foreground) connect()
    }
}

/** Finds Android TV boxes in the Wi-Fi network (the same way the Google TV app does). */
class Discovery(ctx: Context, private val type: String = "_androidtvremote2._tcp") {
    data class Dev(val name: String, val host: String)

    val devices = MutableStateFlow<List<Dev>>(emptyList())
    private val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var running = false

    private val listener = object : NsdManager.DiscoveryListener {
        override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) { running = false }
        override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
        override fun onDiscoveryStarted(serviceType: String?) {}
        override fun onDiscoveryStopped(serviceType: String?) {}
        override fun onServiceLost(serviceInfo: NsdServiceInfo?) {}
        override fun onServiceFound(info: NsdServiceInfo) {
            synchronized(this@Discovery) { queue.addLast(info) }
            next()
        }
    }

    @Suppress("DEPRECATION")
    private fun next() {
        val info = synchronized(this) {
            if (resolving || queue.isEmpty()) return
            resolving = true
            queue.removeFirst()
        }
        try {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                    synchronized(this@Discovery) { resolving = false }
                    next()
                }
                override fun onServiceResolved(si: NsdServiceInfo) {
                    val addr = si.host?.hostAddress
                    if (addr != null && !addr.contains(":")) {
                        // Chromecasts publish their friendly name in the "fn" TXT record
                        val fn = try { si.attributes["fn"]?.let { String(it, Charsets.UTF_8) } } catch (_: Exception) { null }
                        val d = Dev(fn?.takeIf { it.isNotBlank() } ?: si.serviceName ?: addr, addr)
                        devices.value = (devices.value.filter { it.host != addr } + d)
                    }
                    synchronized(this@Discovery) { resolving = false }
                    next()
                }
            })
        } catch (_: Exception) {
            synchronized(this) { resolving = false }
        }
    }

    fun start() {
        if (running) return
        running = true
        try { nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) } catch (_: Exception) { running = false }
    }

    fun stop() {
        if (!running) return
        running = false
        try { nsd.stopServiceDiscovery(listener) } catch (_: Exception) {}
    }
}
