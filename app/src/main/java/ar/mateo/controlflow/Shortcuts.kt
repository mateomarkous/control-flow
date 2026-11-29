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

/** Widget para la pantalla de inicio: abrir el control y prender / apagar deco y tele juntos sin abrir la app. */
class TvWidget : AppWidgetProvider() {
    companion object {
        private const val A_WATCH = "ar.mateo.controlflow.W_WATCH"
        private const val A_POWER = "ar.mateo.controlflow.W_POWER"

        private fun views(ctx: Context): RemoteViews = RemoteViews(ctx.packageName, R.layout.widget_tv).apply {
            fun pi(action: String, code: Int) = PendingIntent.getBroadcast(
                ctx, code, Intent(ctx, TvWidget::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val open = PendingIntent.getActivity(ctx, 3, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            setOnClickPendingIntent(R.id.w_watch, open)
            setOnClickPendingIntent(R.id.w_power, pi(A_POWER, 2))
            setOnClickPendingIntent(R.id.w_open, open)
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
        Scenes.toast(app, if (action == A_WATCH) "Prendiendo la tele…" else "Deco y tele…")
        val job = AppScope.launch {
            val msg = if (action == A_WATCH) Scenes.watchTv(app) else Scenes.powerAll(app)
            Scenes.toast(app, msg)
        }
        AppScope.launch {
            withTimeoutOrNull(9_000) { job.join() }
            try { pending.finish() } catch (_: Exception) {}
        }
    }
}

/**
 * Widget chico (1×1): solo el botón de encendido. Prende o apaga el deco y la tele juntos
 * (igual que el botón de encendido del control). Se pone turquesa cuando la tele está prendida.
 */
class PowerWidget : AppWidgetProvider() {
    companion object {
        private const val A_TOGGLE = "ar.mateo.controlflow.W_TOGGLE"
        @Volatile private var busy = false

        private fun views(ctx: Context): RemoteViews = RemoteViews(ctx.packageName, R.layout.widget_power).apply {
            val on = Tv.isOn.value == true
            setImageViewResource(R.id.p_bg, if (on) R.drawable.widget_circle_on else R.drawable.widget_circle_dark)
            setImageViewResource(R.id.p_icon, if (on) R.drawable.ic_power_dark else R.drawable.ic_power)
            setOnClickPendingIntent(
                R.id.p_btn,
                PendingIntent.getBroadcast(ctx, 11, Intent(ctx, PowerWidget::class.java).setAction(A_TOGGLE),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        }

        fun refreshAll(ctx: Context) {
            try {
                val m = AppWidgetManager.getInstance(ctx)
                val ids = m.getAppWidgetIds(ComponentName(ctx, PowerWidget::class.java))
                if (ids.isNotEmpty()) m.updateAppWidget(ids, views(ctx))
            } catch (_: Exception) {}
        }
    }

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        Tv.init(ctx)
        mgr.updateAppWidget(ids, views(ctx))
        AppScope.launch { Tv.refresh(); refreshAll(ctx.applicationContext) }
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action != A_TOGGLE || busy) return
        busy = true
        val app = ctx.applicationContext
        val pending = goAsync()
        Scenes.toast(app, "Deco y tele…")
        val job = AppScope.launch {
            try {
                val msg = Scenes.powerAll(app)
                Scenes.toast(app, msg)
            } finally { busy = false; refreshAll(app) }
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

/** Acceso rápido «Control Flow» (como el de Google TV): abre el control directamente. */
class ControlTile : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        val t = qsTile ?: return
        t.label = "Control Flow"
        t.state = Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= 29) t.subtitle = "Abrir control"
        t.updateTile()
    }

    override fun onClick() {
        super.onClick()
        openApp()
    }
}
