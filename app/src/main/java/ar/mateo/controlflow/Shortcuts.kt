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

/** Piezas compartidas por los tres widgets. */
private object W {
    fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 3, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun status(): String {
        if (Tv.saved.value == null) return "Deco Flow"
        return when (Tv.isOn.value) { true -> "Tele prendida"; false -> "Tele apagada"; else -> "Deco y tele" }
    }

    /** Pinta un botón de encendido: turquesa si la tele está prendida, oscuro si no. */
    fun paintPower(v: RemoteViews, bg: Int, icon: Int) {
        val on = Tv.isOn.value == true
        v.setImageViewResource(bg, if (on) R.drawable.widget_circle_on else R.drawable.widget_circle_dark)
        v.setImageViewResource(icon, if (on) R.drawable.ic_power_dark else R.drawable.ic_power)
    }

    fun update(ctx: Context, cls: Class<*>, views: (Context) -> RemoteViews) {
        try {
            val m = AppWidgetManager.getInstance(ctx)
            val ids = m.getAppWidgetIds(ComponentName(ctx, cls))
            if (ids.isNotEmpty()) m.updateAppWidget(ids, views(ctx))
        } catch (_: Exception) {}
    }

    @Volatile var powerBusy = false

    /** Ejecuta algo desde un widget sin que Android corte el proceso a la mitad. */
    fun run(receiver: android.content.BroadcastReceiver, block: suspend () -> Unit) {
        val pending = receiver.goAsync()
        val job = AppScope.launch { try { block() } catch (_: Exception) {} }
        AppScope.launch {
            withTimeoutOrNull(9_000) { job.join() }
            try { pending.finish() } catch (_: Exception) {}
        }
    }

    /** Encendido conjunto (deco + tele), con aviso y sin repetir si ya está trabajando. */
    fun powerAll(receiver: android.content.BroadcastReceiver, app: Context) {
        if (powerBusy) return
        powerBusy = true
        Scenes.toast(app, "Deco y tele…", Aviso.Tipo.Espera)
        run(receiver) {
            try { Scenes.toast(app, Scenes.powerAll(app)) } finally { powerBusy = false; refreshAll(app) }
        }
    }

    fun refreshAll(ctx: Context) {
        TvWidget.refreshAll(ctx); PowerWidget.refreshAll(ctx); BigWidget.refreshAll(ctx)
    }
}

/** Widget de una línea: nombre y estado, botón para abrir el control y botón de encendido (deco + tele). */
class TvWidget : AppWidgetProvider() {
    companion object {
        private const val A_POWER = "ar.mateo.controlflow.W_POWER"

        private fun views(ctx: Context): RemoteViews = RemoteViews(ctx.packageName, R.layout.widget_tv).apply {
            setTextViewText(R.id.w_status, W.status())
            W.paintPower(this, R.id.w_power_bg, R.id.w_power_icon)
            setOnClickPendingIntent(R.id.w_open, W.openApp(ctx))
            setOnClickPendingIntent(R.id.w_watch, W.openApp(ctx))
            setOnClickPendingIntent(
                R.id.w_power,
                PendingIntent.getBroadcast(ctx, 2, Intent(ctx, TvWidget::class.java).setAction(A_POWER),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        }

        fun refreshAll(ctx: Context) = W.update(ctx, TvWidget::class.java) { views(it) }
    }

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        Tv.init(ctx)
        mgr.updateAppWidget(ids, views(ctx))
        AppScope.launch { Tv.refresh(); W.refreshAll(ctx.applicationContext) }
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action != A_POWER) return
        W.powerAll(this, ctx.applicationContext)
    }
}

/**
 * Widget chico (1×1): solo el botón de encendido. Prende o apaga el deco y la tele juntos
 * (igual que el botón de encendido del control). Se pone turquesa cuando la tele está prendida.
 */
class PowerWidget : AppWidgetProvider() {
    companion object {
        private const val A_TOGGLE = "ar.mateo.controlflow.W_TOGGLE"

        private fun views(ctx: Context): RemoteViews = RemoteViews(ctx.packageName, R.layout.widget_power).apply {
            W.paintPower(this, R.id.p_bg, R.id.p_icon)
            setOnClickPendingIntent(
                R.id.p_btn,
                PendingIntent.getBroadcast(ctx, 11, Intent(ctx, PowerWidget::class.java).setAction(A_TOGGLE),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        }

        fun refreshAll(ctx: Context) = W.update(ctx, PowerWidget::class.java) { views(it) }
    }

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        Tv.init(ctx)
        mgr.updateAppWidget(ids, views(ctx))
        AppScope.launch { Tv.refresh(); W.refreshAll(ctx.applicationContext) }
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action != A_TOGGLE) return
        W.powerAll(this, ctx.applicationContext)
    }
}

/**
 * Widget grande (4×3): casi todo el control sin abrir la app.
 * Encendido (deco + tele), abrir control, volumen, canales, cruz con OK, atrás, inicio, pausa y Flow.
 */
class BigWidget : AppWidgetProvider() {
    companion object {
        private const val A_POWER = "ar.mateo.controlflow.B_POWER"
        private const val A_KEY = "ar.mateo.controlflow.B_KEY"
        private const val A_FLOW = "ar.mateo.controlflow.B_FLOW"
        private const val PLAY_PAUSE = 85

        private fun pi(ctx: Context, action: String, code: Int): PendingIntent = PendingIntent.getBroadcast(
            ctx, 2000 + code,
            Intent(ctx, BigWidget::class.java).setAction(action).putExtra("k", code)
                .setData(android.net.Uri.parse("controlflow://widget/$action/$code")),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun views(ctx: Context): RemoteViews = RemoteViews(ctx.packageName, R.layout.widget_big).apply {
            setTextViewText(R.id.b_status, W.status())
            W.paintPower(this, R.id.b_power_bg, R.id.b_power_icon)
            setOnClickPendingIntent(R.id.b_open, W.openApp(ctx))
            setOnClickPendingIntent(R.id.b_remote, W.openApp(ctx))
            setOnClickPendingIntent(R.id.b_power, pi(ctx, A_POWER, 0))
            setOnClickPendingIntent(R.id.b_flow, pi(ctx, A_FLOW, 1))
            listOf(
                R.id.b_vol_up to K.VOL_UP, R.id.b_vol_down to K.VOL_DOWN,
                R.id.b_ch_up to K.CH_UP, R.id.b_ch_down to K.CH_DOWN,
                R.id.b_up to K.UP, R.id.b_down to K.DOWN, R.id.b_left to K.LEFT, R.id.b_right to K.RIGHT, R.id.b_ok to K.OK,
                R.id.b_back to K.BACK, R.id.b_home to K.HOME, R.id.b_play to PLAY_PAUSE,
            ).forEach { (id, code) -> setOnClickPendingIntent(id, pi(ctx, A_KEY, code)) }
        }

        fun refreshAll(ctx: Context) = W.update(ctx, BigWidget::class.java) { views(it) }
    }

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        Tv.init(ctx)
        mgr.updateAppWidget(ids, views(ctx))
        AppScope.launch { Tv.refresh(); W.refreshAll(ctx.applicationContext) }
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        val app = ctx.applicationContext
        when (intent.action) {
            A_POWER -> W.powerAll(this, app)
            A_KEY, A_FLOW -> {
                val code = intent.getIntExtra("k", -1)
                val flow = intent.action == A_FLOW
                W.run(this) {
                    Ctl.init(app)
                    if (Ctl.ensureConnected(6_000)) {
                        if (flow) Ctl.openFlow() else if (code > 0) Ctl.key(code)
                    } else Scenes.toast(app, "No pude conectar con el deco.")
                    Ctl.releaseLater()
                }
            }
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
