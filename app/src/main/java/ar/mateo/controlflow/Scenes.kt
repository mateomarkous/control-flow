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
            "ar.com.flow.androidtv_stb" -> "Flow"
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
        if (connected) { delay(700); Ctl.openApp(Apps.FLOW) }
        Ctl.releaseLater()
        return when {
            !tvOk && !connected -> "No pude prender la tele ni conectar con el deco."
            !tvOk -> "Abrí Flow, pero la tele no respondió."
            !connected -> "Tele prendida, pero no pude conectar con el deco."
            else -> null
        }
    }

    /** Prende o apaga la tele según cómo esté. */
    suspend fun togglePower(ctx: Context): String? {
        Tv.init(ctx)
        if (Tv.saved.value == null) return "Configurá la tele en la app (mantené apretado el botón TV)."
        val on = Tv.refresh() == true
        val ok = if (on) Tv.powerOff() else Tv.powerOn()
        return if (ok) null else if (on) "La tele no se apagó." else "La tele no se prendió."
    }

    fun toast(ctx: Context, msg: String?) {
        if (msg == null) return
        try { android.widget.Toast.makeText(ctx.applicationContext, msg, android.widget.Toast.LENGTH_LONG).show() } catch (_: Exception) {}
    }
}
