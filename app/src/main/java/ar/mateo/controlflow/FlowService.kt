package ar.mateo.controlflow

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media.VolumeProviderCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Control de Flow en la notificación y en la pantalla bloqueada:
 * pausa/play, canal anterior/siguiente, volumen (también con los botones del celular).
 * Con la app cerrada no queda conectada: cada botón conecta, manda la tecla y corta a los 30 s.
 * La notificación se cierra sola a los 10 minutos sin usarla.
 */
class FlowService : Service() {
    companion object {
        private const val CHANNEL = "flow_controls"
        private const val NOTIF_ID = 43
        private const val A_PLAY = "ar.mateo.controlflow.FLOW_PLAY"
        private const val A_CH_UP = "ar.mateo.controlflow.FLOW_CH_UP"
        private const val A_CH_DOWN = "ar.mateo.controlflow.FLOW_CH_DOWN"
        private const val A_VOL_UP = "ar.mateo.controlflow.FLOW_VOL_UP"
        private const val A_VOL_DOWN = "ar.mateo.controlflow.FLOW_VOL_DOWN"
        private const val A_CLOSE = "ar.mateo.controlflow.FLOW_CLOSE"
        private const val MEDIA_PLAY_PAUSE = 85

        @Volatile var running = false
            private set

        /** Con la pantalla apagada no se mantiene la conexión con el deco. */
        @Volatile var screenOn = true
            private set

        /** Minutos sin usar la notificación (con la app cerrada) hasta que se cierra sola. */
        private const val IDLE_CLOSE_MS = 10 * 60_000L

        /** El usuario puede apagar el control en la notificación desde la app. */
        fun enabled(ctx: Context) = ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).getBoolean("flow_notif", true)
        fun setEnabled(ctx: Context, on: Boolean) {
            ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putBoolean("flow_notif", on).apply()
            if (on) start(ctx) else if (running) ctx.startService(Intent(ctx, FlowService::class.java).setAction(A_CLOSE))
        }

        /** Arranca el control en la notificación (solo si hay deco vinculado). */
        fun start(ctx: Context) {
            if (running) return
            Ctl.init(ctx)
            if (Ctl.host == null || !enabled(ctx)) return
            running = true
            try {
                androidx.core.content.ContextCompat.startForegroundService(ctx, Intent(ctx, FlowService::class.java))
            } catch (_: Exception) { running = false }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var session: MediaSessionCompat
    private var lastUse = System.currentTimeMillis()
    private var stopped = false

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Manda una tecla; si la conexión estaba cortada (lo normal con la app cerrada), primero se reconecta (1–2 s).
     * Después de usarla, la conexión se corta sola a los 30 s si la app no está abierta.
     */
    private fun use(code: Int) = use { code }

    /** La tecla se elige recién al conectar (así sabe qué app está en la tele). */
    private fun use(code: () -> Int) {
        lastUse = System.currentTimeMillis()
        if (Ctl.conn.value == Conn.Connected) { Ctl.key(code()); Ctl.releaseLater() }
        else scope.launch { if (Ctl.ensureConnected(6_000)) { Ctl.key(code()); Ctl.releaseLater() } }
    }

    /** Pausa / play: en Flow, que ignora la tecla de Play/Pausa, manda OK (igual que el botón de la app). */
    private fun playPause() = use { if (Ctl.flowOnScreen()) K.OK else MEDIA_PLAY_PAUSE }

    /** Al bloquear la pantalla se corta la conexión con el deco (ahorro de batería). */
    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            when (i?.action) {
                Intent.ACTION_SCREEN_OFF -> { screenOn = false; if (!Ctl.isForeground) Ctl.disconnect() }
                Intent.ACTION_SCREEN_ON -> screenOn = true
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        running = true
        Ctl.init(this); Tv.init(this)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Control de Flow", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            })
        }
        session = MediaSessionCompat(this, "ControlFlowDeco").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() { playPause() }
                override fun onPause() { playPause() }
                override fun onSkipToNext() { use(K.CH_UP) }
                override fun onSkipToPrevious() { use(K.CH_DOWN) }
                override fun onCustomAction(action: String?, extras: android.os.Bundle?) {
                    when (action) { A_VOL_UP -> use(K.VOL_UP); A_VOL_DOWN -> use(K.VOL_DOWN) }
                }
                override fun onStop() { finish() }
            })
            // Los botones de volumen del celular (incluso con la pantalla bloqueada) mueven el volumen de la tele
            setPlaybackToRemote(object : VolumeProviderCompat(VolumeProviderCompat.VOLUME_CONTROL_RELATIVE, 100, 50) {
                override fun onAdjustVolume(direction: Int) {
                    if (direction > 0) use(K.VOL_UP) else if (direction < 0) use(K.VOL_DOWN)
                }
            })
            isActive = true
        }
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, NOTIF_ID, build(), type)
        update()

        if (Ctl.conn.value != Conn.Connected && Ctl.conn.value != Conn.Connecting) Ctl.connect()
        scope.launch { Ctl.currentApp.collect { update() } }
        scope.launch { Ctl.conn.collect { update() } }
        try {
            registerReceiver(screenReceiver, android.content.IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON)
            })
        } catch (_: Exception) {}
        // Ahorro de batería: no le pregunta nada a la tele. Con la app abierta cuenta como uso;
        // con la app cerrada la conexión se corta sola (Ctl.releaseLater) y la notificación se cierra a los 10 min.
        scope.launch {
            while (true) {
                delay(60_000)
                val now = System.currentTimeMillis()
                if (Ctl.isForeground) { lastUse = now; continue }
                if (now - lastUse > IDLE_CLOSE_MS) { finish(); break }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            A_PLAY -> playPause()
            A_CH_UP -> use(K.CH_UP)
            A_CH_DOWN -> use(K.CH_DOWN)
            A_VOL_UP -> use(K.VOL_UP)
            A_VOL_DOWN -> use(K.VOL_DOWN)
            A_CLOSE -> finish()
        }
        return START_NOT_STICKY
    }

    private fun finish() {
        if (stopped) return
        stopped = true
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        try { unregisterReceiver(screenReceiver) } catch (_: Exception) {}
        scope.cancel()
        try { session.isActive = false; session.release() } catch (_: Exception) {}
        if (!Ctl.isForeground) Ctl.disconnect()
        super.onDestroy()
    }

    private fun subtitle(): String {
        val c = Ctl.conn.value
        return when {
            c == Conn.Connecting -> "Conectando con el deco…"
            c != Conn.Connected -> "Tocá un botón para controlar el deco"
            else -> Scenes.appLabel(Ctl.currentApp.value)?.let { "En pantalla: $it" } ?: (Ctl.boxName ?: "Flowbox")
        }
    }

    private fun update() {
        if (stopped) return
        session.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, "Control Flow")
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, subtitle())
                .build()
        )
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(
                    PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or PlaybackStateCompat.ACTION_PLAY_PAUSE or
                        PlaybackStateCompat.ACTION_SKIP_TO_NEXT or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or PlaybackStateCompat.ACTION_STOP
                )
                .addCustomAction(PlaybackStateCompat.CustomAction.Builder(A_VOL_DOWN, "Bajar volumen", R.drawable.ic_vol_down).build())
                .addCustomAction(PlaybackStateCompat.CustomAction.Builder(A_VOL_UP, "Subir volumen", R.drawable.ic_vol_up).build())
                .setState(PlaybackStateCompat.STATE_PLAYING, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build()
        )
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try { nm.notify(NOTIF_ID, build()) } catch (_: Exception) {}
    }

    private fun pi(action: String, code: Int): PendingIntent =
        PendingIntent.getService(this, 100 + code, Intent(this, FlowService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun build(): android.app.Notification {
        val open = PendingIntent.getActivity(this, 10, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("Control Flow")
            .setContentText(subtitle())
            .setContentIntent(open)
            .setDeleteIntent(pi(A_CLOSE, 6))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(R.drawable.ic_ch_down, "Canal −", pi(A_CH_DOWN, 1))
            .addAction(android.R.drawable.ic_media_pause, "Pausa", pi(A_PLAY, 2))
            .addAction(R.drawable.ic_ch_up, "Canal +", pi(A_CH_UP, 3))
            .addAction(R.drawable.ic_vol_down, "Vol −", pi(A_VOL_DOWN, 4))
            .addAction(R.drawable.ic_vol_up, "Vol +", pi(A_VOL_UP, 5))
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }
}
