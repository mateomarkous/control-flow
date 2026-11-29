package ar.mateo.controlflow

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Widget para la pantalla de inicio: «Ver tele» y prender / apagar la tele sin abrir la app. */
class TvWidget : AppWidgetProvider() {
    companion object {
        private const val A_WATCH = "ar.mateo.controlflow.W_WATCH"
        private const val A_POWER = "ar.mateo.controlflow.W_POWER"

        private fun views(ctx: Context): RemoteViews = RemoteViews(ctx.packageName, R.layout.widget_tv).apply {
            fun pi(action: String, code: Int) = PendingIntent.getBroadcast(
                ctx, code, Intent(ctx, TvWidget::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            setOnClickPendingIntent(R.id.w_watch, pi(A_WATCH, 1))
            setOnClickPendingIntent(R.id.w_power, pi(A_POWER, 2))
            setOnClickPendingIntent(
                R.id.w_open,
                PendingIntent.getActivity(ctx, 3, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        }

        fun refreshAll(ctx: Context) {
            try {
                val m = AppWidgetManager.getInstance(ctx)
                val ids = m.getAppWidgetIds(ComponentName(ctx, TvWidget::class.java))
                if (ids.isNotEmpty()) m.updateAppWidget(ids, views(ctx))
            } catch (_: Exception) {}
        }
    }

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        mgr.updateAppWidget(ids, views(ctx))
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        val action = intent.action
        if (action != A_WATCH && action != A_POWER) return
        val app = ctx.applicationContext
        val pending = goAsync()
        Scenes.toast(app, if (action == A_WATCH) "Prendiendo la tele…" else "Tele…")
        val job = AppScope.launch {
            val msg = if (action == A_WATCH) Scenes.watchTv(app) else Scenes.togglePower(app)
            Scenes.toast(app, msg)
        }
        AppScope.launch {
            withTimeoutOrNull(9_000) { job.join() }
            try { pending.finish() } catch (_: Exception) {}
        }
    }
}

/** Abre la app desde un acceso rápido (cerrando el panel). */
private fun TileService.openApp() {
    val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (Build.VERSION.SDK_INT >= 34) {
        startActivityAndCollapse(PendingIntent.getActivity(this, 7, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    } else {
        @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
        startActivityAndCollapse(i)
    }
}

/** Acceso rápido «Tele»: prende / apaga, y muestra si está prendida. */
class TvTile : TileService() {
    private fun render(on: Boolean?, busy: String? = null) {
        val t = qsTile ?: return
        val configured = Tv.saved.value != null
        t.label = "Tele"
        t.state = if (configured && on == true) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= 29) t.subtitle = busy ?: when {
            !configured -> "Configurar"
            on == true -> "Prendida"
            on == false -> "Apagada"
            else -> ""
        }
        t.updateTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        Tv.init(this)
        render(Tv.isOn.value)
        AppScope.launch { render(Tv.refresh()) }
    }

    override fun onClick() {
        super.onClick()
        Tv.init(this)
        if (Tv.saved.value == null) { openApp(); return }
        val wasOn = Tv.isOn.value == true
        render(Tv.isOn.value, if (wasOn) "Apagando…" else "Prendiendo…")
        AppScope.launch {
            val msg = Scenes.togglePower(this@TvTile)
            render(Tv.isOn.value)
            Scenes.toast(this@TvTile, msg)
        }
    }
}

/** Acceso rápido «Ver tele»: prende la tele y abre Flow. */
class WatchTile : TileService() {
    private fun render(busy: String? = null) {
        val t = qsTile ?: return
        t.label = "Ver tele"
        t.state = if (busy != null) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= 29) t.subtitle = busy ?: "Tele + Flow"
        t.updateTile()
    }

    override fun onStartListening() { super.onStartListening(); render() }

    override fun onClick() {
        super.onClick()
        Ctl.init(this); Tv.init(this)
        if (Ctl.host == null && Tv.saved.value == null) { openApp(); return }
        render("Prendiendo…")
        AppScope.launch {
            val msg = Scenes.watchTv(this@WatchTile)
            render()
            Scenes.toast(this@WatchTile, msg)
        }
    }
}
