package ar.mateo.controlflow

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay

/** Corrutinas que siguen vivas aunque se cierre la pantalla (widget, accesos rápidos, notificación). */
object AppScope : CoroutineScope by CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** Acciones de un toque, compartidas por la app, el widget y los accesos rápidos. */
object Scenes {
    /** Nombre lindo de la app que está en pantalla en la tele. */
    fun appLabel(pkg: String?): String? {
        if (pkg.isNullOrBlank()) return null
        Ctl.shortcuts.value.firstOrNull { it.packageName() == pkg }?.let { return it.name }
        return when (pkg) {
            "ar.com.flow.androidtv_stb", "ar.com.flow.androidtv" -> "Flow"
            "com.netflix.ninja" -> "Netflix"
            "com.google.android.youtube.tv", "com.google.android.youtube.tvkids" -> "YouTube"
            "com.amazon.amazonvideo.livingroom" -> "Prime Video"
            "com.disney.disneyplus" -> "Disney+"
            "com.wbd.stream", "com.hbo.hbonow" -> "HBO Max"
            "com.spotify.tv.android" -> "Spotify"
            "com.apple.atve.androidtv.appletv" -> "Apple TV"
            "com.cbs.ott", "com.cbs.ca" -> "Paramount+"
            "com.google.android.tvlauncher", "com.google.android.apps.tv.launcherx", "com.android.tv.settings" -> "Inicio"
            else -> pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        }
    }

    /** "Ver tele": prende la tele (si está configurada) y abre Flow en el deco. Devuelve un aviso o null si salió bien. */
    suspend fun watchTv(ctx: Context): String? {
        Ctl.init(ctx); Tv.init(ctx)
        val tvOk = if (Tv.saved.value != null) Tv.powerOn() else true
        if (Ctl.host == null) return if (tvOk) "Falta vincular el deco en la app." else "No pude prender la tele."
        val connected = Ctl.ensureConnected(12_000)
        if (connected) { delay(700); Ctl.openFlow() }
        Ctl.releaseLater()
        return when {
            !tvOk && !connected -> "No pude prender la tele ni conectar con el deco."
            !tvOk -> "Abrí Flow, pero la tele no respondió."
            !connected -> "Tele prendida, pero no pude conectar con el deco."
            else -> null
        }
    }

    /**
     * Botón de encendido del control: prende o apaga el deco Y la tele juntos.
     * Primero el deco, después la tele. Devuelve un aviso o null si salió bien.
     */
    suspend fun powerAll(ctx: Context): String? {
        Ctl.init(ctx); Tv.init(ctx)
        val hasTv = Tv.saved.value != null
        val connected = Ctl.ensureConnected(8_000)
        if (!hasTv) { // sin tele configurada: el botón funciona como siempre
            if (connected) Ctl.key(K.POWER)
            return if (connected) null else "No pude conectar con el deco."
        }
        val tvOn = Tv.refresh() == true
        val box = Ctl.boxOn.value
        val turnOff = tvOn || box == true
        if (turnOff) {
            if (connected && box != false) {
                Ctl.key(K_SLEEP)
                delay(1500)
                if (Ctl.boxOn.value == true) Ctl.key(K.POWER) // por si el deco no entiende "dormir"
                delay(800)
            }
            val ok = Tv.powerOff()
            return when {
                !connected && !ok -> "No pude apagar ni el deco ni la tele."
                !connected -> "Apagué la tele, pero no pude conectar con el deco."
                !ok -> "Apagué el deco, pero la tele no se apagó."
                else -> null
            }
        } else {
            if (connected) {
                Ctl.key(K_WAKEUP)
                delay(1200)
                if (Ctl.boxOn.value == false) Ctl.key(K.POWER)
            }
            val ok = Tv.powerOn(wasOff = true)
            return when {
                !connected && !ok -> "No pude prender ni el deco ni la tele."
                !connected -> "Prendí la tele, pero no pude conectar con el deco."
                !ok -> "Prendí el deco, pero la tele no se prendió."
                else -> null
            }
        }
    }
    private const val K_SLEEP = 223
    private const val K_WAKEUP = 224

    /** Prende o apaga la tele según cómo esté. */
    suspend fun togglePower(ctx: Context): String? {
        Tv.init(ctx)
        if (Tv.saved.value == null) return "Configurá la tele en la app (mantené apretado el botón TV)."
        val on = Tv.refresh() == true
        val ok = if (on) Tv.powerOff() else Tv.powerOn(wasOff = true)
        return if (ok) null else if (on) "La tele no se apagó." else "La tele no se prendió."
    }

    /** Aviso: con la app a la vista, la píldora de la app; con la app cerrada (widget, acceso rápido), el cartel de Android. */
    fun toast(ctx: Context, msg: String?, tipo: Aviso.Tipo = Aviso.Tipo.Error) {
        if (msg == null) return
        if (Ctl.isForeground) { Aviso.mostrar(msg, tipo); return }
        try { android.widget.Toast.makeText(ctx.applicationContext, msg, android.widget.Toast.LENGTH_LONG).show() } catch (_: Exception) {}
    }
}
