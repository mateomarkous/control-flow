package ar.mateo.controlflow

import android.os.Bundle
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

// Android key codes (same ones the Flow remote sends)
object K {
    const val HOME = 3; const val BACK = 4
    const val D0 = 7 // 0..9 = 7..16
    const val UP = 19; const val DOWN = 20; const val LEFT = 21; const val RIGHT = 22; const val OK = 23
    const val VOL_UP = 24; const val VOL_DOWN = 25; const val POWER = 26
    const val MUTE = 164 // silenciar / volver el sonido (la misma tecla hace las dos cosas)
    const val EXIT = 111 // ESCAPE
    const val CH_UP = 166; const val CH_DOWN = 167
    const val GUIDE = 172; const val TV_INPUT = 178; const val LAST = 229
    const val PLAY = 126; const val PAUSE = 127
}

object Apps {
    const val NETFLIX = "netflix://"
    const val YOUTUBE = "https://www.youtube.com"
    const val PRIME = "https://app.primevideo.com"
    const val DISNEY = "https://www.disneyplus.com"
    const val HBO = "market://launch?id=com.wbd.stream"
    const val FLOW = "market://launch?id=ar.com.flow.androidtv_stb"
}

private val Bg = Fx.Bg
private val Body = Fx.CardTop
private val BodyDark = Fx.Card
private val Btn = Fx.Key
private val BtnPressed = Fx.KeyPressed
private val Label = Fx.Text
private val Turq = Fx.Turq
private val TurqPressed = Fx.TurqDeep

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Ctl.init(this)
        CastCtl.init(this)
        Tv.init(this)
        setContent { AppRoot() }
    }

    override fun onStart() { super.onStart(); Ctl.onStart(); CastCtl.onStart(); FlowService.start(this) }
    override fun onStop() { super.onStop(); Ctl.onStop(); CastCtl.onStop() }

    /** The phone's volume buttons control the TV (Flow tab) or the Chromecast (Chromecast tab). */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        val up = keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP
        val down = keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN
        if (up || down) {
            if (UiState.tab == 0 && Ctl.host != null && Ctl.conn.value == Conn.Connected) {
                Ctl.key(if (up) K.VOL_UP else K.VOL_DOWN); return true
            }
            if (UiState.tab == 1 && CastCtl.state.value.conn == Conn.Connected && !CastCtl.state.value.fixedVolume) {
                CastCtl.volumeStep(if (up) 0.05 else -0.05); return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP || keyCode == android.view.KeyEvent.KEYCODE_VOLUME_DOWN) {
            if ((UiState.tab == 0 && Ctl.conn.value == Conn.Connected) || (UiState.tab == 1 && CastCtl.state.value.conn == Conn.Connected)) return true
        }
        return super.onKeyUp(keyCode, event)
    }
}

/** Small UI state shared with the activity. */
object UiState {
    @Volatile var tab = 0
    var showFlowInfo by mutableStateOf(false)
    var showTv by mutableStateOf(false)
    var showFlowTest by mutableStateOf(false)
    var showRespaldo by mutableStateOf(false)
}

@Composable
fun AppRoot() {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE) }
    var tab by remember { mutableStateOf(prefs.getInt("tab", 0)) }
    UiState.tab = tab
    // Permiso de notificaciones (controles en la notificación y la pantalla bloqueada)
    val askNotif = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { ok -> if (ok) FlowService.start(ctx) }
    LaunchedEffect(Unit) {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) askNotif.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Turq, onPrimary = Fx.OnTurq, secondary = Turq, onSecondary = Fx.OnTurq,
            background = Bg, onBackground = Label, surface = Fx.Card, onSurface = Label,
            surfaceVariant = Fx.Key, onSurfaceVariant = Fx.Sub, outline = Fx.Line, outlineVariant = Fx.Line,
            surfaceContainer = Fx.CardTop, surfaceContainerHigh = Fx.CardTop, surfaceContainerHighest = Fx.Key,
            error = Fx.Red,
        ),
        shapes = androidx.compose.material3.Shapes(
            small = RoundedCornerShape(14.dp), medium = RoundedCornerShape(18.dp),
            large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(30.dp),
        ),
    ) {
        Surface(Modifier.fillMaxSize(), color = Bg) {
            Box(Modifier.fillMaxSize().systemBarsPadding()) {
                Column(Modifier.fillMaxSize()) {
                    TabSwitch(tab) { tab = it; prefs.edit().putInt("tab", it).apply() }
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        if (tab == 0) FlowTab() else CastScreen()
                    }
                    if (UiState.showTv) TvDialog(onClose = { UiState.showTv = false })
                }
                // Avisos de la app: bajan debajo de la barra de arriba y se van solos
                AvisoHost(Modifier.padding(top = 66.dp))
            }
        }
    }
}

@Composable
private fun TabSwitch(selected: Int, onSelect: (Int) -> Unit) {
    val conn by Ctl.conn.collectAsState()
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TvButton()
        Spacer(Modifier.width(12.dp))
        TabPills(selected, onSelect, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        // Estado de la conexión con el deco (tocar: reconectar / cambiar deco)
        if (selected == 0 && Ctl.host != null) {
            val color = when (conn) {
                Conn.Connected -> Fx.Green
                Conn.Connecting, Conn.Idle -> Fx.Amber
                else -> Fx.Red
            }
            var pressed by remember { mutableStateOf(false) }
            val sc = pressScale(pressed)
            Box(
                Modifier.size(46.dp).graphicsLayer { scaleX = sc; scaleY = sc }
                    .keySurface(CircleShape, pressed)
                    .pointerInput(Unit) { detectTapGestures(onPress = { pressed = true; tryAwaitRelease(); pressed = false }, onTap = { UiState.showFlowInfo = true }) },
                contentAlignment = Alignment.Center,
            ) { Box(Modifier.size(22.dp).glow(color, spread = 1.1f), contentAlignment = Alignment.Center) { Box(Modifier.size(10.dp).clip(CircleShape).background(color)) } }
        } else Spacer(Modifier.size(46.dp))
    }
}

@Composable
private fun TabPills(selected: Int, onSelect: (Int) -> Unit, modifier: Modifier) {
    val labels = listOf("Flow", "Chromecast")
    BoxWithConstraints(
        modifier.height(46.dp).shadow(10.dp, RoundedCornerShape(23.dp), ambientColor = Color.Black, spotColor = Color.Black)
            .clip(RoundedCornerShape(23.dp)).background(Fx.Card).border(1.dp, Fx.CardEdge, RoundedCornerShape(23.dp)).padding(4.dp),
    ) {
        val w = maxWidth / labels.size
        val x by androidx.compose.animation.core.animateDpAsState(
            w * selected, androidx.compose.animation.core.spring(dampingRatio = 0.75f, stiffness = 500f), label = "tab",
        )
        // indicador que se desliza (color liso, con sombra suave)
        Box(
            Modifier.offset(x = x).width(w).fillMaxHeight()
                .shadow(4.dp, RoundedCornerShape(19.dp), ambientColor = Color.Black, spotColor = Color.Black)
                .clip(RoundedCornerShape(19.dp)).background(Turq)
        )
        Row(Modifier.fillMaxSize()) {
            labels.forEachIndexed { i, label ->
                val on = i == selected
                val col by androidx.compose.animation.animateColorAsState(if (on) Fx.OnTurq else Fx.Sub, label = "tabc")
                Box(
                    Modifier.weight(1f).fillMaxSize().clip(RoundedCornerShape(19.dp))
                        .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) { onSelect(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (i == 0) RemoteTabIcon(col) else CastTabIcon(col)
                        Spacer(Modifier.width(7.dp))
                        Text(label, color = col, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
        }
    }
}

/** Ícono de la pestaña Flow: un control remoto. */
@Composable
private fun RemoteTabIcon(c: Color) = Canvas(Modifier.size(16.dp)) {
    val w = size.width; val h = size.height
    drawRoundRect(c, topLeft = Offset(w * 0.28f, h * 0.04f), size = androidx.compose.ui.geometry.Size(w * 0.44f, h * 0.92f),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.16f), style = Stroke(width = w * 0.11f))
    drawCircle(c, radius = w * 0.08f, center = Offset(w * 0.5f, h * 0.3f))
    drawCircle(c, radius = w * 0.05f, center = Offset(w * 0.5f, h * 0.6f))
    drawCircle(c, radius = w * 0.05f, center = Offset(w * 0.5f, h * 0.76f))
}

/** Ícono de la pestaña Chromecast: una pantalla con ondas en la esquina. */
@Composable
private fun CastTabIcon(c: Color) = Canvas(Modifier.size(16.dp)) {
    val w = size.width; val h = size.height; val sw = w * 0.11f
    val p = Path()
    p.moveTo(w * 0.06f, h * 0.38f); p.lineTo(w * 0.06f, h * 0.14f); p.lineTo(w * 0.94f, h * 0.14f)
    p.lineTo(w * 0.94f, h * 0.86f); p.lineTo(w * 0.6f, h * 0.86f)
    drawPath(p, c, style = Stroke(width = sw, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
    drawCircle(c, radius = w * 0.07f, center = Offset(w * 0.08f, h * 0.84f))
    drawArc(c, -90f, 90f, false, topLeft = Offset(w * 0.08f - w * 0.26f, h * 0.84f - w * 0.26f),
        size = androidx.compose.ui.geometry.Size(w * 0.52f, w * 0.52f), style = Stroke(width = sw, cap = StrokeCap.Round))
    drawArc(c, -90f, 90f, false, topLeft = Offset(w * 0.08f - w * 0.46f, h * 0.84f - w * 0.46f),
        size = androidx.compose.ui.geometry.Size(w * 0.92f, w * 0.92f), style = Stroke(width = sw, cap = StrokeCap.Round))
}

/** Ventanas con el mismo estilo que las tarjetas del control: fondo de tarjeta, esquinas de 24 y borde fino. */
private val DialogShape = RoundedCornerShape(24.dp)
private val DialogMod = Modifier.border(1.dp, Fx.CardEdge, DialogShape)

/** The original Flowbox remote (unchanged behaviour). */
@Composable
fun FlowTab() {
    val conn by Ctl.conn.collectAsState()
    var setup by remember { mutableStateOf(Ctl.host == null) }
    LaunchedEffect(conn) { if (conn == Conn.NeedPairing) setup = true }
    if (setup) {
        SetupScreen(
            repairHost = if (conn == Conn.NeedPairing) Ctl.host else null,
            onDone = { setup = false },
            onCancel = if (Ctl.host != null) ({ setup = false; Ctl.cancelPairing(); Ctl.connect() }) else null,
        )
    } else {
        RemoteScreen(conn, onSetup = { setup = true })
    }
}

// ---------------------------------------------------------------- Remote

@Composable
fun RemoteScreen(conn: Conn, onSetup: () -> Unit) {
    var showKeyboard by remember { mutableStateOf(false) }
    var powerBusy by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var editIndex by remember { mutableStateOf<Int?>(null) } // -1 = new shortcut
    val shortcuts by Ctl.shortcuts.collectAsState()
    // Números plegados (por defecto): el control gana alto y todas las teclas quedan más grandes.
    val uiPrefs = remember { ctx.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE) }
    var numsOpen by remember { mutableStateOf(uiPrefs.getBoolean("nums_open", false)) }
    val setNums: (Boolean) -> Unit = { v -> numsOpen = v; uiPrefs.edit().putBoolean("nums_open", v).apply() }
    BoxWithConstraints(Modifier.fillMaxSize().padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 10.dp)) {
        // Fixed rows are sized in "units"; the D-pad takes all the height that is left.
        // Teclado numérico abierto: 4 filas (232 unidades); plegado: una sola tecla «Números» (52).
        val fixedH = if (numsOpen) 702f else 702f - 232f + 52f
        val u = min(maxHeight.value / (fixedH + 230f), maxWidth.value / 370f).dp
        Column(
            Modifier
                .fillMaxSize()
                .cardSurface(RoundedCornerShape(u * 40))
                .padding(horizontal = u * 20, vertical = u * 16),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // MODE · LAST · keyboard · GUIDE · power
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                RoundKey(u, 54, onFire = { Ctl.key(K.TV_INPUT) }) { TextLabel("MODE", u, 12) }
                RoundKey(u, 54, onFire = { Ctl.key(K.LAST) }) { TextLabel("LAST", u, 13) }
                RoundKey(u, 54, onFire = { showKeyboard = true }) { KeyboardIcon(u) }
                RoundKey(u, 54, onFire = { Ctl.key(K.GUIDE) }) { TextLabel("GUIDE", u, 12) }
                RoundKey(u, 54, onFire = {
                    // Prende / apaga el deco y la tele juntos (primero el deco, después la tele)
                    if (!powerBusy) {
                        powerBusy = true
                        val both = Tv.saved.value != null
                        val wait = if (both) Aviso.mostrar("Deco y tele…", Aviso.Tipo.Espera) else -1L
                        scope.launch {
                            val msg = Scenes.powerAll(ctx)
                            powerBusy = false
                            if (msg != null) Scenes.toast(ctx, msg) else Aviso.ocultar(wait)
                        }
                    }
                }) { if (powerBusy) CircularProgressIndicator(Modifier.size(u * 20), color = Turq, strokeWidth = 2.dp) else PowerIcon(u) }
            }
            // D-pad: as big as the remaining space allows
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(vertical = u * 8), contentAlignment = Alignment.Center) {
                val d = min(maxWidth.value * 0.80f, maxHeight.value) / u.value
                DPad(u, d.toInt())
            }
            Spacer(Modifier.height(u * 12)) // aire entre la rueda y el botón flow
            // Back · flow · EXIT
            Box(Modifier.fillMaxWidth().height(u * 64)) {
                Box(Modifier.align(Alignment.TopStart).offset(x = u * 6)) {
                    RoundKey(u, 56, onFire = { Ctl.key(K.BACK) }) { BackIcon(u) }
                }
                Box(Modifier.align(Alignment.BottomCenter)) {
                    RoundKey(u, 64, bg = Turq, bgPressed = TurqPressed, onFire = { Ctl.openFlow() }) {
                        Text("flow", color = Fx.OnTurq, fontSize = sp(u, 23), fontWeight = FontWeight.SemiBold)
                    }
                }
                Box(Modifier.align(Alignment.TopEnd).offset(x = -u * 6)) {
                    RoundKey(u, 56, onFire = { Ctl.key(K.EXIT) }) { TextLabel("EXIT", u, 14) }
                }
            }
            Spacer(Modifier.height(u * 6))
            // VOL · home · CH
            Row(Modifier.fillMaxWidth().padding(horizontal = u * 6), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Rocker(u, "VOL", { Ctl.key(K.VOL_UP) }, { Ctl.key(K.VOL_DOWN) }, top = { PlusIcon(u) }, bottom = { MinusIcon(u) })
                // silenciar + home arriba y, debajo, Play | Pausa (los dos pisos miden 150 de ancho)
                Column(Modifier.height(u * 150), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.SpaceBetween) {
                    Row(Modifier.width(u * 150), horizontalArrangement = Arrangement.SpaceBetween) {
                        RoundKey(u, 70, onFire = { Ctl.key(K.MUTE) }) { MuteIcon(u) }
                        RoundKey(u, 70, onFire = { Ctl.key(K.HOME) }) { RingIcon(u) }
                    }
                    MediaPill(u, onPlay = { Ctl.play() }, onPause = { Ctl.pause() })
                }
                Rocker(u, "CH", { Ctl.key(K.CH_UP) }, { Ctl.key(K.CH_DOWN) }, top = { Chevron(u, up = true) }, bottom = { Chevron(u, up = false) })
            }
            Spacer(Modifier.height(u * 14))
            // App shortcuts: 4 per row. Mantener apretado y soltar = editar; mantener y arrastrar = cambiar de lugar.
            val tiles: List<Int> = shortcuts.indices.toList() + (if (shortcuts.size < 8) listOf(-1) else emptyList())
            val bounds = remember { androidx.compose.runtime.mutableStateMapOf<Int, androidx.compose.ui.geometry.Rect>() }
            var dragFrom by remember { mutableStateOf<Int?>(null) }
            var dragOff by remember { mutableStateOf(Offset.Zero) }
            var dragCenter by remember { mutableStateOf<Offset?>(null) }
            val dropTarget: Int? = dragFrom?.let { from ->
                val c = dragCenter?.plus(dragOff) ?: return@let null
                shortcuts.indices.firstOrNull { it != from && bounds[it]?.contains(c) == true }
            }
            tiles.chunked(4).forEachIndexed { r, row ->
                if (r > 0) Spacer(Modifier.height(u * 8))
                // la fila del botón que se arrastra va por encima de las otras (si no, quedaría tapado al bajarlo)
                Row(Modifier.fillMaxWidth().zIndex(if ((dragFrom ?: -9) in row) 1f else 0f), horizontalArrangement = Arrangement.spacedBy(u * 8)) {
                    for (i in row) {
                        if (i == -1) AddTile(u, Modifier.weight(1f)) { editIndex = -1 }
                        else {
                            val sc = shortcuts[i]
                            val isDragged = dragFrom == i
                            ShortcutTile(
                                u, sc,
                                Modifier.weight(1f)
                                    .onGloballyPositioned { bounds[i] = it.boundsInRoot() }
                                    .zIndex(if (isDragged) 1f else 0f)
                                    .graphicsLayer { if (isDragged) { translationX = dragOff.x; translationY = dragOff.y } },
                                dragging = isDragged, target = dropTarget == i,
                                onTap = { Ctl.openShortcut(i) }, onLongPress = { editIndex = i },
                                onDragStart = { dragFrom = i; dragOff = Offset.Zero; dragCenter = bounds[i]?.center },
                                onDrag = { d -> dragOff += d },
                                onDragEnd = {
                                    val to = dropTarget
                                    dragFrom = null; dragOff = Offset.Zero; dragCenter = null
                                    if (to != null && to != i) {
                                        val l = Ctl.shortcuts.value.toMutableList()
                                        if (i in l.indices && to in l.indices) { val item = l.removeAt(i); l.add(to, item); Ctl.saveShortcuts(l) }
                                    }
                                },
                            )
                        }
                    }
                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            Spacer(Modifier.height(u * 14))
            // Numbers: wide keys using the full width. Se pliegan con «Ocultar» y se abren con «Números».
            if (!numsOpen) {
                WideKey(u, Modifier.fillMaxWidth(), onFire = { setNums(true) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextLabel("123", u, 18, FontWeight.Bold)
                        Spacer(Modifier.width(u * 10))
                        Text("Números", color = Fx.Sub, fontSize = sp(u, 15), fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
            } else {
                val rows = listOf(listOf(1, 2, 3), listOf(4, 5, 6), listOf(7, 8, 9), listOf(-2, 0, -1))
                rows.forEachIndexed { r, row ->
                    if (r > 0) Spacer(Modifier.height(u * 8))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(u * 10)) {
                        for (n in row) {
                            if (n == -2) WideKey(u, Modifier.weight(1f), onFire = { setNums(false) }) {
                                Text("Ocultar", color = Fx.Sub, fontSize = sp(u, 14), fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                            else if (n < 0) Spacer(Modifier.weight(1f))
                            else WideKey(u, Modifier.weight(1f), onFire = { Ctl.key(K.D0 + n) }) { TextLabel("$n", u, 24, FontWeight.Normal) }
                        }
                    }
                }
            }
        }
    }

    if (showKeyboard) KeyboardDialog(onClose0 = { showKeyboard = false })
    if (UiState.showFlowTest) FlowTestDialog(onClose = { UiState.showFlowTest = false })
    if (UiState.showRespaldo) RespaldoDialog(onClose = { UiState.showRespaldo = false })
    editIndex?.let { idx -> ShortcutDialog(idx, onClose = { editIndex = null }) }

    if (UiState.showFlowInfo) {
        val current by Ctl.currentApp.collectAsState()
        AlertDialog(
            modifier = DialogMod, shape = DialogShape, containerColor = Fx.Card, tonalElevation = 0.dp,
            onDismissRequest = { UiState.showFlowInfo = false },
            title = { Text("Conexión") },
            text = {
                Column {
                Text(
                    "Deco: ${Ctl.boxName ?: "Flowbox"} (${Ctl.host ?: "-"})\nEstado: " + when (conn) {
                        Conn.Connected -> "conectado"
                        Conn.Connecting -> "conectando…"
                        Conn.Idle -> "desconectado"
                        Conn.NeedPairing -> "hay que vincular de nuevo"
                        is Conn.Error -> "error: ${conn.msg}"
                    } + (current?.let { "\nEn pantalla: ${Scenes.appLabel(it)}" } ?: "")
                )
                    val ctxN = LocalContext.current
                    var notifOn by remember { mutableStateOf(FlowService.enabled(ctxN)) }
                    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Control en la notificación", color = Label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Text("Pausa, canal y volumen con la pantalla bloqueada", color = Fx.Sub, fontSize = 12.sp)
                        }
                        androidx.compose.material3.Switch(
                            checked = notifOn,
                            onCheckedChange = { notifOn = it; FlowService.setEnabled(ctxN, it) },
                            colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = Turq, checkedThumbColor = Fx.OnTurq),
                        )
                    }
                    TextButton(onClick = { UiState.showFlowInfo = false; UiState.showFlowTest = true }, modifier = Modifier.padding(top = 8.dp)) {
                        Text("Probar con Flow (botón flow, Play/Pausa, teclado)", fontSize = 13.sp)
                    }
                    TextButton(onClick = { UiState.showFlowInfo = false; UiState.showRespaldo = true }) {
                        Text("Copia de seguridad (guardar o restaurar)", fontSize = 13.sp)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { UiState.showFlowInfo = false; Ctl.connect() }) { Text("Reconectar") } },
            dismissButton = { TextButton(onClick = { UiState.showFlowInfo = false; onSetup() }) { Text("Cambiar deco / vincular") } },
        )
    }
}

/** Fila de arriba del control: qué hay en pantalla en la tele + botón «Ver tele» (prende la tele y abre Flow). */
@Composable
private fun NowRow(u: Dp, conn: Conn) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val cur by Ctl.currentApp.collectAsState()
    val tv by Tv.saved.collectAsState()
    val tvOn by Tv.isOn.collectAsState()
    var busy by remember { mutableStateOf(false) }
    val off = tv != null && tvOn == false
    val label = when {
        off -> "Tele apagada"
        conn != Conn.Connected -> "Conectando con el deco…"
        cur != null -> Scenes.appLabel(cur) ?: "Flow"
        else -> "Flow"
    }
    val live = !off && conn == Conn.Connected
    Row(Modifier.fillMaxWidth().height(u * 40), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(50)).background(Color(0x0DFFFFFF))
                .border(1.dp, Fx.Line, RoundedCornerShape(50)).padding(horizontal = u * 14),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(u * 16).glow(if (live) Turq else Fx.Sub, if (live) 1f else 0f, 1.1f), contentAlignment = Alignment.Center) {
                Box(Modifier.size(u * 7).clip(CircleShape).background(if (live) Turq else Fx.Sub))
            }
            Spacer(Modifier.width(u * 8))
            Column {
                Text(if (live) "EN PANTALLA" else "ESTADO", color = Fx.Sub, fontSize = sp(u, 9), fontWeight = FontWeight.Bold, letterSpacing = sp(u, 1))
                androidx.compose.animation.AnimatedContent(label, label = "now") { t ->
                    Text(t, color = Label, fontSize = sp(u, 14), fontWeight = FontWeight.SemiBold, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.width(u * 10))
        var pressed by remember { mutableStateOf(false) }
        val sc = pressScale(pressed, 0.94f)
        val shape = RoundedCornerShape(50)
        Row(
            Modifier.fillMaxHeight()
                .graphicsLayer { scaleX = sc; scaleY = sc }
                .glow(Turq, if (pressed) 0.3f else 0.6f, 0.9f)
                .keySurface(shape, pressed, top = Fx.TurqTop, bottom = Fx.TurqDeep, pressedColor = Fx.TurqDeep, elevation = 8.dp)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = { pressed = true; tryAwaitRelease(); pressed = false },
                        onTap = {
                            if (busy) return@detectTapGestures
                            busy = true
                            scope.launch {
                                val msg = Scenes.watchTv(ctx)
                                busy = false
                                Scenes.toast(ctx, msg)
                            }
                        },
                    )
                }
                .padding(horizontal = u * 16),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(u * 16), color = Fx.OnTurq, strokeWidth = 2.dp)
            else Canvas(Modifier.size(u * 12)) {
                val p = Path(); p.moveTo(size.width * 0.1f, 0f); p.lineTo(size.width, size.height / 2); p.lineTo(size.width * 0.1f, size.height); p.close()
                drawPath(p, Fx.OnTurq)
            }
            Spacer(Modifier.width(u * 8))
            Text(if (busy) "Prendiendo…" else "Ver tele", color = Fx.OnTurq, fontSize = sp(u, 14), fontWeight = FontWeight.Bold)
        }
    }
}

/** Colors available for shortcut labels. */
val ShortcutColors = listOf(
    Color(0xFFD81F26), Color(0xFF202020), Color(0xFF1B2530), Color(0xFF13235E),
    Color(0xFF2A1F8F), Color(0xFF1DB954), Color(0xFF0064FF), Color(0xFFE5A00D),
)

@Composable
fun WideKey(u: Dp, modifier: Modifier, repeat: Boolean = false, onFire: () -> Unit, content: @Composable () -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val fire by rememberUpdatedState(onFire)
    val haptic = rememberHaptic()
    val shape = RoundedCornerShape(u * 20)
    val sc = pressScale(pressed, 0.94f)
    Box(
        modifier.height(u * 52)
            .graphicsLayer { scaleX = sc; scaleY = sc }
            .keySurface(shape, pressed, elevation = 8.dp)
            .pressKey(repeat, { pressed = it }, { _, _ -> fire() }, haptic),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
fun ShortcutTile(
    u: Dp, sc: Ctl.Shortcut, modifier: Modifier,
    dragging: Boolean = false, target: Boolean = false,
    onTap: () -> Unit, onLongPress: () -> Unit,
    onDragStart: () -> Unit = {}, onDrag: (Offset) -> Unit = {}, onDragEnd: () -> Unit = {},
) {
    var pressed by remember { mutableStateOf(false) }
    val tap by rememberUpdatedState(onTap)
    val long by rememberUpdatedState(onLongPress)
    val dStart by rememberUpdatedState(onDragStart)
    val dMove by rememberUpdatedState(onDrag)
    val dEnd by rememberUpdatedState(onDragEnd)
    val view = LocalView.current
    val shape = RoundedCornerShape(u * 18)
    val lift by androidx.compose.animation.core.animateFloatAsState(if (dragging) 1.06f else 1f, label = "lift")
    val scale = pressScale(pressed, 0.94f) * lift
    val brand = ShortcutColors.getOrElse(sc.color) { ShortcutColors[1] }
    // los colores muy oscuros (negro, azul noche) se muestran turquesa para que se distingan del fondo
    val dot = if (brand.red + brand.green + brand.blue < 0.45f) Turq else brand
    Row(
        modifier.height(u * 46)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .keySurface(shape, pressed, elevation = if (dragging) 22.dp else 8.dp)
            .let { if (target) it.border(2.dp, Turq, shape) else it }
            .pointerInput(Unit) {
                // Tocar = abrir · mantener y soltar = editar · mantener y mover = arrastrar a otro lugar
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    val slop = viewConfiguration.touchSlop
                    var released = false
                    var movedEarly = false
                    val beforeHold = withTimeoutOrNull(400) {
                        while (true) {
                            val ev = awaitPointerEvent()
                            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) { released = true; break }
                            if ((c.position - down.position).getDistance() > slop * 2) { movedEarly = true; break }
                        }
                    }
                    if (beforeHold != null) {
                        pressed = false
                        if (released && !movedEarly) { view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); tap() }
                        return@awaitEachGesture
                    }
                    pressed = false
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    var moving = false
                    var start: Offset? = null
                    while (true) {
                        val ev = awaitPointerEvent()
                        val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        val st = start ?: c.position.also { start = it }
                        if (!moving && (c.position - st).getDistance() > slop) { moving = true; dStart() }
                        if (moving) { c.consume(); dMove(c.position - c.previousPosition) }
                    }
                    if (moving) dEnd() else long()
                }
            }
            .padding(horizontal = u * 8),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val ctxI = LocalContext.current
        val icon = remember(sc) { AppIcons.forShortcut(ctxI, sc) }
        val label = if (icon != null) AppIcons.cleanName(sc.name) else sc.name
        if (icon != null) {
            // solo el ícono real de la app (el que Android tiene de la app instalada en el celular), sin nombre
            androidx.compose.foundation.Image(
                bitmap = icon, contentDescription = label,
                modifier = Modifier.size(u * 30).clip(RoundedCornerShape(u * 8)),
            )
        } else {
            Box(Modifier.size(u * 7).clip(CircleShape).background(dot))
            Spacer(Modifier.width(u * 6))
            Text(
                label, color = Label,
                fontSize = sp(u, if (label.length > 8) 11 else 14), fontWeight = FontWeight.SemiBold, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun AddTile(u: Dp, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(u * 18)
    Box(
        modifier.height(u * 46).clip(shape).background(Color(0x0DFFFFFF)).border(1.dp, Fx.Line, shape).clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) { Text("+  App", color = Fx.Sub, fontSize = sp(u, 14), fontWeight = FontWeight.SemiBold) }
}

/** Add / edit a shortcut. index = -1 creates a new one. */
@Composable
fun ShortcutDialog(index: Int, onClose: () -> Unit) {
    val list = Ctl.shortcuts.value
    val editing = list.getOrNull(index)
    val current by Ctl.currentApp.collectAsState()
    var name by remember { mutableStateOf(editing?.name ?: "") }
    var link by remember { mutableStateOf(editing?.link ?: "") }
    var pkg by remember { mutableStateOf(editing?.packageName()) }
    var color by remember { mutableStateOf(editing?.color ?: 1) }
    var testResult by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        modifier = DialogMod, shape = DialogShape, containerColor = Fx.Card, tonalElevation = 0.dp,
        onDismissRequest = onClose,
        title = { Text(if (editing == null) "Nuevo botón" else "Editar botón") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(14) }, singleLine = true,
                    label = { Text("Nombre del botón") }, modifier = Modifier.fillMaxWidth(),
                )
                Text("1. Abrí la app en la tele con el control y tocá:", color = Fx.Sub, fontSize = 13.sp)
                FxButton(
                    if (current != null) "Usar la app en pantalla" else "Esperando a que el deco informe la app…",
                    Modifier.fillMaxWidth(), primary = true, enabled = current != null, busy = current == null,
                ) { current?.let { pkg = it; link = Ctl.defaultLinkFor(it); testResult = null } }
                current?.let { Text("En pantalla ahora: ${Scenes.appLabel(it) ?: it}  ·  $it", color = Fx.Green, fontSize = 12.sp) }
                pkg?.let { Text("App elegida: $it", color = Label, fontSize = 13.sp) }
                Text("2. Link para abrirla (el deco abre apps con links):", color = Fx.Sub, fontSize = 13.sp)
                OutlinedTextField(
                    value = link, onValueChange = { link = it.trim(); testResult = null }, singleLine = true,
                    label = { Text("Link") }, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                val suggestions = pkg?.let { Ctl.knownLinks[it] }.orEmpty()
                if (suggestions.isNotEmpty()) {
                    Text("Links sugeridos (tocá uno):", color = Fx.Sub, fontSize = 12.sp)
                    for (sug in suggestions) {
                        Text(sug, color = Turq, fontSize = 13.sp, modifier = Modifier.clickable { link = sug; testResult = null }.padding(vertical = 2.dp))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FxButton("Probar", enabled = link.isNotBlank()) {
                        testResult = "Probando…"
                        Ctl.testLaunch(link, pkg) { ok ->
                            testResult = when (ok) { true -> "ok:Abrió la app"; false -> "err:No abrió, probá otro link"; null -> "Enviado (no puedo verificar sin app elegida)" }
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    testResult?.let { r ->
                        val tipo = when { r.startsWith("ok:") -> Aviso.Tipo.Ok; r.startsWith("err:") -> Aviso.Tipo.Error; r == "Probando…" -> Aviso.Tipo.Espera; else -> Aviso.Tipo.Info }
                        StatusLine(r.substringAfter(':'), tipo, Modifier.weight(1f))
                    }
                }
                // El color solo se usa en el puntito cuando la app no tiene ícono en el celular
                val ctxD = LocalContext.current
                val hasIcon = remember(name, link, pkg) { AppIcons.forShortcut(ctxD, Ctl.Shortcut(name.ifBlank { "x" }, link, color, pkg)) != null }
                if (!hasIcon) {
                    Text("Color del nombre", color = Label, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ShortcutColors.forEachIndexed { i, c ->
                            Box(
                                Modifier.size(26.dp).clip(CircleShape).background(c)
                                    .border(if (i == color) 3.dp else 1.dp, if (i == color) Turq else Color(0x55FFFFFF), CircleShape)
                                    .clickable { color = i }
                            )
                        }
                    }
                }
                if (editing != null) {
                    Text("Para cambiarlo de lugar, mantenelo apretado en el control y arrastralo.", color = Fx.Sub, fontSize = 12.sp)
                    FxButton("Borrar botón", Modifier.fillMaxWidth(), danger = true) {
                        Ctl.saveShortcuts(list.filterIndexed { i, _ -> i != index }); onClose()
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val sc = Ctl.Shortcut(name.trim(), link, color, pkg)
                    val l = list.toMutableList()
                    if (editing == null) l.add(sc) else l[index] = sc
                    Ctl.saveShortcuts(l); onClose()
                },
                enabled = name.isNotBlank() && link.isNotBlank(),
            ) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancelar") } },
    )
}

@Composable
private fun sp(u: Dp, v: Int): TextUnit = with(LocalDensity.current) { (u * v).toSp() }

@Composable
private fun TextLabel(t: String, u: Dp, size: Int, weight: FontWeight = FontWeight.SemiBold) =
    Text(t, color = Label, fontSize = sp(u, size), fontWeight = weight, textAlign = TextAlign.Center, maxLines = 1)

/** Press handling shared by every key: haptic tick, fire, and optional auto-repeat while held. */
private fun Modifier.pressKey(
    repeat: Boolean,
    onPressed: (Boolean) -> Unit,
    fire: (Offset, IntSize) -> Unit,
    haptic: () -> Unit,
): Modifier = this.pointerInput(repeat) {
    detectTapGestures(onPress = { pos ->
        onPressed(true)
        haptic()
        fire(pos, size)
        if (repeat) {
            coroutineScope {
                val job = launch {
                    delay(450)
                    while (isActive) { fire(pos, size); delay(110) }
                }
                tryAwaitRelease()
                job.cancel()
            }
        } else {
            tryAwaitRelease()
        }
        onPressed(false)
    })
}

@Composable
private fun rememberHaptic(): () -> Unit {
    val view = LocalView.current
    return remember(view) { { view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) } }
}

@Composable
fun RoundKey(
    u: Dp,
    diameter: Int,
    bg: Color = Btn,
    bgPressed: Color = BtnPressed,
    repeat: Boolean = false,
    onFire: () -> Unit,
    content: @Composable () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val fire by rememberUpdatedState(onFire)
    val haptic = rememberHaptic()
    val accent = bg != Btn
    val sc = pressScale(pressed)
    Box(
        Modifier
            .size(u * diameter)
            .graphicsLayer { scaleX = sc; scaleY = sc }
            .let { if (accent) it.glow(bg, if (pressed) 0.4f else 0.8f) else it }
            .keySurface(
                CircleShape, pressed,
                top = if (accent) Fx.TurqTop else Fx.KeyTop,
                bottom = if (accent) bgPressed else Fx.Key,
                pressedColor = if (accent) bgPressed else Fx.KeyPressed,
            )
            .pressKey(repeat, { pressed = it }, { _, _ -> fire() }, haptic),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
fun StatusKey(u: Dp, conn: Conn, onClick: () -> Unit) {
    val color = when (conn) {
        Conn.Connected -> Fx.Green
        Conn.Connecting, Conn.Idle -> Fx.Amber
        else -> Fx.Red
    }
    Box(
        Modifier.size(u * 66).keySurface(CircleShape, false).clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(u * 16).clip(CircleShape).background(color))
    }
}

@Composable
fun DPad(u: Dp, diameter: Int) {
    var pressedKey by remember { mutableStateOf(0) }
    var swiping by remember { mutableStateOf(false) }
    val haptic = rememberHaptic()
    val okFrac = 0.44f // OK button diameter relative to the ring
    val okScale = pressScale(pressedKey == K.OK, 0.94f)
    fun keyAt(p: Offset, s: IntSize): Int {
        val cx = s.width / 2f; val cy = s.height / 2f
        val dx = p.x - cx; val dy = p.y - cy
        if (hypot(dx, dy) < s.width * okFrac / 2f) return K.OK
        return if (abs(dx) > abs(dy)) (if (dx > 0) K.RIGHT else K.LEFT) else (if (dy > 0) K.DOWN else K.UP)
    }
    Box(
        Modifier
            .size(u * diameter)
            .glow(Turq, if (swiping) 0.95f else 0.55f, 1.18f)
            .shadow(14.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(CircleShape)
            .background(Brush.verticalGradient(listOf(Fx.TurqTop, Turq, Fx.TurqDeep)))
            .border(1.dp, Brush.verticalGradient(listOf(Color(0x55FFFFFF), Color(0x00FFFFFF))), CircleShape)
            .pointerInput(Unit) {
                // Tocar = flecha / OK · mantener = repetir · deslizar = moverse como en un touchpad
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val k = keyAt(down.position, size)
                    pressedKey = k
                    val slop = viewConfiguration.touchSlop * 1.5f
                    var lastPos = down.position
                    val decided = withTimeoutOrNull(420L) {
                        var r = 0
                        while (r == 0) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull { it.id == down.id }
                            if (ch == null || !ch.pressed) r = 1
                            else if ((ch.position - down.position).getDistance() > slop) { lastPos = ch.position; r = 2 }
                        }
                        r
                    }
                    when (decided) {
                        1 -> { haptic(); Ctl.key(k) }
                        2 -> {
                            pressedKey = 0; swiping = true
                            val step = size.width * 0.13f
                            var acc = lastPos - down.position
                            var prev = lastPos
                            fun emit() {
                                while (abs(acc.x) >= step || abs(acc.y) >= step) {
                                    if (abs(acc.x) >= abs(acc.y)) {
                                        val right = acc.x > 0
                                        Ctl.key(if (right) K.RIGHT else K.LEFT)
                                        acc = Offset(acc.x - (if (right) step else -step), acc.y)
                                    } else {
                                        val dn = acc.y > 0
                                        Ctl.key(if (dn) K.DOWN else K.UP)
                                        acc = Offset(acc.x, acc.y - (if (dn) step else -step))
                                    }
                                    haptic()
                                }
                            }
                            emit()
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!ch.pressed) break
                                acc += ch.position - prev
                                prev = ch.position
                                ch.consume()
                                emit()
                            }
                            swiping = false
                        }
                        else -> {
                            // sigue apretado sin moverse: repetir
                            haptic(); Ctl.key(k)
                            if (k == K.OK) waitForUpOrCancellation()
                            else {
                                var up = false
                                while (!up) {
                                    val released = withTimeoutOrNull(110L) {
                                        var gone = false
                                        while (!gone) { val ev = awaitPointerEvent(); if (ev.changes.none { it.pressed }) gone = true }
                                        true
                                    }
                                    if (released == true) up = true else Ctl.key(k)
                                }
                            }
                        }
                    }
                    pressedKey = 0
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // pressed highlight on the ring + subtle arrow marks
        Canvas(Modifier.fillMaxSize()) {
            val r = size.minDimension / 2f
            val c = center
            val mark = Color(0x660F2E2D)
            val hl = Color(0x26000000)
            if (pressedKey in listOf(K.UP, K.DOWN, K.LEFT, K.RIGHT)) {
                val start = when (pressedKey) { K.RIGHT -> -45f; K.DOWN -> 45f; K.LEFT -> 135f; else -> 225f }
                drawArc(hl, start, 90f, true)
            }
            val d = r * 0.80f; val a = r * 0.07f
            fun chevron(dir: Int) {
                val p = Path()
                when (dir) {
                    0 -> { p.moveTo(c.x - a, c.y - d + a); p.lineTo(c.x, c.y - d); p.lineTo(c.x + a, c.y - d + a) }
                    1 -> { p.moveTo(c.x - a, c.y + d - a); p.lineTo(c.x, c.y + d); p.lineTo(c.x + a, c.y + d - a) }
                    2 -> { p.moveTo(c.x - d + a, c.y - a); p.lineTo(c.x - d, c.y); p.lineTo(c.x - d + a, c.y + a) }
                    else -> { p.moveTo(c.x + d - a, c.y - a); p.lineTo(c.x + d, c.y); p.lineTo(c.x + d - a, c.y + a) }
                }
                drawPath(p, mark, style = Stroke(width = r * 0.025f, cap = StrokeCap.Round))
            }
            for (i in 0..3) chevron(i)
        }
        Box(
            Modifier
                .size(u * (diameter * okFrac))
                .graphicsLayer { scaleX = okScale; scaleY = okScale }
                .keySurface(CircleShape, pressedKey == K.OK, elevation = 12.dp),
            contentAlignment = Alignment.Center,
        ) { TextLabel("OK", u, 30, FontWeight.Normal) }
    }
}

@Composable
fun Rocker(
    u: Dp, label: String, onUp: () -> Unit, onDown: () -> Unit,
    top: @Composable () -> Unit, bottom: @Composable () -> Unit,
) {
    var pressed by remember { mutableStateOf(0) }
    val up by rememberUpdatedState(onUp)
    val down by rememberUpdatedState(onDown)
    val haptic = rememberHaptic()
    val shape = RoundedCornerShape(u * 36)
    Column(
        Modifier.width(u * 70).height(u * 150).keySurface(shape, false),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.fillMaxWidth().weight(1f).background(if (pressed == 1) BtnPressed else Color.Transparent)
                .pressKey(true, { pressed = if (it) 1 else 0 }, { _, _ -> up() }, haptic),
            contentAlignment = Alignment.Center,
        ) { top() }
        Text(label, color = Fx.Sub, fontSize = sp(u, 13), fontWeight = FontWeight.Bold, letterSpacing = sp(u, 1))
        Box(
            Modifier.fillMaxWidth().weight(1f).background(if (pressed == 2) BtnPressed else Color.Transparent)
                .pressKey(true, { pressed = if (it) 2 else 0 }, { _, _ -> down() }, haptic),
            contentAlignment = Alignment.Center,
        ) { bottom() }
    }
}

/** Botón partido: Play a la izquierda, Pausa a la derecha. */
@Composable
fun MediaPill(u: Dp, onPlay: () -> Unit, onPause: () -> Unit) {
    var pressed by remember { mutableStateOf(0) }
    val play by rememberUpdatedState(onPlay)
    val pause by rememberUpdatedState(onPause)
    val haptic = rememberHaptic()
    val shape = RoundedCornerShape(u * 28)
    Row(
        Modifier.width(u * 150).height(u * 62).keySurface(shape, false),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.weight(1f).fillMaxHeight().background(if (pressed == 1) BtnPressed else Color.Transparent)
                .pressKey(false, { pressed = if (it) 1 else 0 }, { _, _ -> play() }, haptic),
            contentAlignment = Alignment.Center,
        ) { PlayIcon(u) }
        Box(Modifier.width(1.dp).height(u * 30).background(Fx.Line))
        Box(
            Modifier.weight(1f).fillMaxHeight().background(if (pressed == 2) BtnPressed else Color.Transparent)
                .pressKey(false, { pressed = if (it) 2 else 0 }, { _, _ -> pause() }, haptic),
            contentAlignment = Alignment.Center,
        ) { PauseIcon(u) }
    }
}

@Composable
private fun PlayIcon(u: Dp) = Canvas(Modifier.size(u * 22)) {
    val p = Path()
    p.moveTo(size.width * 0.18f, size.height * 0.06f)
    p.lineTo(size.width * 0.96f, size.height * 0.5f)
    p.lineTo(size.width * 0.18f, size.height * 0.94f)
    p.close()
    drawPath(p, Label)
    drawPath(p, Label, style = Stroke(size.minDimension * 0.08f, join = androidx.compose.ui.graphics.StrokeJoin.Round))
}

@Composable
private fun PauseIcon(u: Dp) = Canvas(Modifier.size(u * 22)) {
    val bw = size.width * 0.28f
    val r = androidx.compose.ui.geometry.CornerRadius(bw * 0.3f)
    drawRoundRect(Label, Offset(size.width * 0.12f, size.height * 0.06f), androidx.compose.ui.geometry.Size(bw, size.height * 0.88f), r)
    drawRoundRect(Label, Offset(size.width * 0.60f, size.height * 0.06f), androidx.compose.ui.geometry.Size(bw, size.height * 0.88f), r)
}

@Composable
fun AppPill(u: Dp, text: String, color: Color, weight: FontWeight, dot: Color? = null, onClick: () -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val fire by rememberUpdatedState(onClick)
    val haptic = rememberHaptic()
    val shape = RoundedCornerShape(u * 22)
    Row(
        Modifier.width(u * 136).height(u * 44)
            .graphicsLayer { val s = if (pressed) 0.95f else 1f; scaleX = s; scaleY = s }
            .keySurface(shape, pressed)
            .pressKey(false, { pressed = it }, { _, _ -> fire() }, haptic),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) {
            Box(Modifier.size(u * 16, u * 12).clip(RoundedCornerShape(u * 3)).background(dot), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(u * 6)) {
                    val p = Path(); p.moveTo(0f, 0f); p.lineTo(size.width, size.height / 2); p.lineTo(0f, size.height); p.close()
                    drawPath(p, Color.White)
                }
            }
            Spacer(Modifier.width(u * 4))
        }
        Text(text, color = color, fontSize = sp(u, 17), fontWeight = weight, maxLines = 1)
    }
}

/**
 * «Probar con Flow»: con Flow abierto en la tele, prueba cada forma de mandar el botón flow y Play/Pausa
 * y deja elegida la que funciona. También prueba el teclado en la búsqueda de Flow.
 */
@Composable
fun FlowTestDialog(onClose: () -> Unit) {
    val haptic = rememberHaptic()
    var way by remember { mutableStateOf(Ctl.flowWay) }
    var media by remember { mutableStateOf(Ctl.mediaMode) }
    val modes = listOf("Play 126 / Pausa 127", "Play/Pausa (85) en los dos", "OK (23) en los dos")
    AlertDialog(
        modifier = DialogMod, shape = DialogShape, containerColor = Fx.Card, tonalElevation = 0.dp,
        onDismissRequest = onClose,
        title = { Text("Probar con Flow") },
        text = {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                Text("Tocá «Probar» en cada opción mirando la tele. La que funcione, marcala con el círculo: queda guardada.", color = Fx.Sub, fontSize = 13.sp)
                FtTitle("Botón flow", "Desde otra app (por ejemplo YouTube), ¿cuál te lleva a Flow?")
                Ctl.flowWays.forEachIndexed { i, w ->
                    FtOption(haptic, way == i, w.label, w.detail, onTry = { Ctl.sendFlowWay(i) }, onPick = { way = i; Ctl.flowWay = i })
                }
                // Buscar la tecla del botón flow del control original, probando una por una
                var ci by remember { mutableStateOf(0) }
                val (code, name) = Ctl.appKeyCandidates[ci]
                FtTitle("Buscar la tecla del botón flow", "Con YouTube abierto, tocá «Mandar» y mirá la tele. Si no pasa nada, «Siguiente». Si te lleva a Flow, «Usar esta».")
                Text("Tecla ${ci + 1} de ${Ctl.appKeyCandidates.size}: $name ($code)" + (if (Ctl.flowKey == code) " · en uso" else ""),
                    color = Label, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                    TextButton(onClick = { haptic(); Ctl.key(code) }) { Text("Mandar") }
                    TextButton(onClick = { haptic(); ci = (ci + 1) % Ctl.appKeyCandidates.size; Ctl.key(Ctl.appKeyCandidates[ci].first) }) { Text("Siguiente") }
                    TextButton(onClick = { Ctl.flowKey = code; way = Ctl.flowWays.size - 1; Ctl.flowWay = way }) { Text("Usar esta") }
                }
                FtTitle("Play y Pausa", "Con un programa andando en Flow, «Probar» manda la pausa (tocalo dos veces para que siga).")
                modes.forEachIndexed { i, m ->
                    FtOption(haptic, media == i, m, if (i == 0) "Anda en YouTube" else "Un solo botón que pausa y sigue",
                        onTry = { Ctl.key(Ctl.pauseKey(i)) }, onPick = { media = i; Ctl.mediaMode = i })
                }
                FtTitle("Teclado", "Abrí la búsqueda de Flow y probá cuál escribe «abc».")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                    FxButton("Rápido") { Ctl.sendText("abc", letterByLetter = false) }
                    FxButton("Letra por letra", primary = true) { Ctl.sendText("abc", letterByLetter = true) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Listo") } },
    )
}

@Composable
private fun FtTitle(t: String, sub: String) {
    Text(t, color = Label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
    Text(sub, color = Fx.Sub, fontSize = 12.sp)
}

@Composable
private fun FtOption(haptic: () -> Unit, selected: Boolean, title: String, detail: String, onTry: () -> Unit, onPick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.RadioButton(
            selected = selected, onClick = onPick,
            colors = androidx.compose.material3.RadioButtonDefaults.colors(selectedColor = Turq),
        )
        Column(Modifier.weight(1f)) {
            Text(title, color = Label, fontSize = 14.sp)
            Text(detail, color = Fx.Sub, fontSize = 11.sp)
        }
        TextButton(onClick = { haptic(); onTry() }) { Text("Probar") }
    }
}

/** Type on the phone and send the text to the search box on the TV. */
@Composable
fun KeyboardDialog(onClose0: () -> Unit) {
    val onClose = { Ctl.stopFlowTyping(); onClose0() } // cerrar el teclado corta la escritura en Flow
    var text by remember { mutableStateOf("") }
    var lastSent by remember { mutableStateOf<String?>(null) }
    var letters by remember { mutableStateOf(Ctl.suggestLetterByLetter()) }
    var flowMode by remember { mutableStateOf(Ctl.flowOnScreen()) }
    val focus = remember { FocusRequester() }
    val haptic = rememberHaptic()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    LaunchedEffect(Unit) { delay(150); try { focus.requestFocus() } catch (_: Exception) {} }
    fun send(search: Boolean) {
        haptic()
        val t = text
        if (flowMode) { if (t.isNotEmpty()) { Ctl.typeInFlow(t); lastSent = t; text = "" }; return }
        Ctl.stopFlowTyping()
        val viaKeys = letters || !Ctl.imeActive()
        if (t.isNotEmpty()) { Ctl.sendText(t, letters); lastSent = t; text = "" }
        // Con letras sueltas (YouTube) el foco queda en el micrófono: Enter lo activaría. YouTube ya busca solo.
        if (search && !viaKeys) {
            // Letra por letra tarda un poco: el ENTER va después de la última letra
            val wait = 0L
            scope.launch { delay(wait); Ctl.key(66) }
        }
    }
    AlertDialog(
        modifier = DialogMod, shape = DialogShape, containerColor = Fx.Card, tonalElevation = 0.dp,
        onDismissRequest = onClose,
        title = { Text("Teclado") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Primero abrí la búsqueda en la tele (que aparezca su teclado). Después escribí acá.", color = Fx.Sub, fontSize = 13.sp)
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, singleLine = true,
                    placeholder = { Text("¿Qué querés buscar?") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { send(search = !flowMode && !letters && Ctl.imeActive()) }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                // «Buscar» (Enter) solo sirve con el teclado de Android (Netflix). En YouTube y Flow el Enter
                // aprieta lo que esté marcado (el micrófono, un menú), así que ahí se muestra solo «Enviar».
                val enterOk = !flowMode && !letters && Ctl.imeActive()
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FxButton("Enviar", primary = !enterOk, enabled = text.isNotEmpty()) { send(search = false) }
                    if (enterOk) FxButton("Buscar", primary = true, icon = { c -> SearchIcon(c, 15.dp) }) { send(search = true) }
                    Spacer(Modifier.weight(1f))
                    RoundKey(1.dp, 46, repeat = true, onFire = { Ctl.key(67) }) { BackspaceIcon(Label, 16.dp) }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Teclado de Flow", color = Label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(if (flowMode) "El control mueve el cursor por el teclado de Flow (despacio). Antes dejá marcada la «a». Cerrar lo corta." else "Para la búsqueda de Flow (se prende sola si estás en Flow).",
                            color = Fx.Sub, fontSize = 12.sp)
                    }
                    androidx.compose.material3.Switch(
                        checked = flowMode, onCheckedChange = { flowMode = it },
                        colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = Turq, checkedThumbColor = Fx.OnTurq),
                    )
                }
                if (!flowMode) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Letra por letra", color = Label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("Probalo si el texto no aparece en la tele. YouTube anda en modo rápido.", color = Fx.Sub, fontSize = 12.sp)
                    }
                    androidx.compose.material3.Switch(
                        checked = letters,
                        onCheckedChange = { letters = it; Ctl.rememberLetterByLetter(it) },
                        colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = Turq, checkedThumbColor = Fx.OnTurq),
                    )
                }
                lastSent?.let {
                    StatusLine("Enviado: «$it»", Aviso.Tipo.Ok)
                    if (!letters && !flowMode) TextButton(onClick = { letters = true; Ctl.rememberLetterByLetter(true); Ctl.sendText(it, letterByLetter = true) }) {
                        Text("¿No apareció en la tele? Mandarlo letra por letra", fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Cerrar") } },
    )
}

// ---- small drawn icons
@Composable
private fun KeyboardIcon(u: Dp) = Canvas(Modifier.size(u * 28, u * 20)) {
    val w = size.minDimension * 0.09f
    drawRoundRect(Label, style = Stroke(w), cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height * 0.15f))
    val kx = size.width / 6f; val ky = size.height / 4f
    for (r in 1..2) for (c in 1..5) drawCircle(Label, radius = w * 0.7f, center = Offset(c * kx, r * ky))
    drawLine(Label, Offset(kx * 1.6f, ky * 3.1f), Offset(kx * 4.4f, ky * 3.1f), w, StrokeCap.Round)
}
@Composable
private fun PowerIcon(u: Dp) = Canvas(Modifier.size(u * 24)) {
    val w = size.minDimension * 0.11f
    drawArc(Label, -60f, 300f, false, style = Stroke(w, cap = StrokeCap.Round))
    drawLine(Label, Offset(center.x, size.height * 0.02f), Offset(center.x, size.height * 0.45f), w, StrokeCap.Round)
}

@Composable
private fun BackIcon(u: Dp) = Canvas(Modifier.size(u * 26)) {
    val w = size.minDimension * 0.1f
    val p = Path()
    p.moveTo(size.width * 0.28f, size.height * 0.3f)
    p.lineTo(size.width * 0.65f, size.height * 0.3f)
    p.cubicTo(size.width * 0.95f, size.height * 0.3f, size.width * 0.95f, size.height * 0.8f, size.width * 0.65f, size.height * 0.8f)
    p.lineTo(size.width * 0.3f, size.height * 0.8f)
    drawPath(p, Label, style = Stroke(w, cap = StrokeCap.Round))
    val h = Path()
    h.moveTo(size.width * 0.45f, size.height * 0.1f)
    h.lineTo(size.width * 0.22f, size.height * 0.3f)
    h.lineTo(size.width * 0.45f, size.height * 0.5f)
    drawPath(h, Label, style = Stroke(w, cap = StrokeCap.Round))
}

@Composable
private fun RingIcon(u: Dp) = Canvas(Modifier.size(u * 40)) {
    drawCircle(Label, radius = size.minDimension * 0.42f, style = Stroke(size.minDimension * 0.1f))
}

/** Silenciar: parlante con una cruz. No muestra si la tele está en silencio porque el deco no lo avisa de forma confiable. */
@Composable
private fun MuteIcon(u: Dp) = Canvas(Modifier.size(u * 30)) {
    val w = size.width; val h = size.height; val sw = w * 0.085f
    val p = Path()
    p.moveTo(w * 0.05f, h * 0.36f); p.lineTo(w * 0.22f, h * 0.36f)
    p.lineTo(w * 0.48f, h * 0.14f); p.lineTo(w * 0.48f, h * 0.86f)
    p.lineTo(w * 0.22f, h * 0.64f); p.lineTo(w * 0.05f, h * 0.64f); p.close()
    drawPath(p, Label)
    drawPath(p, Label, style = Stroke(sw * 0.7f, join = androidx.compose.ui.graphics.StrokeJoin.Round))
    drawLine(Label, Offset(w * 0.66f, h * 0.36f), Offset(w * 0.94f, h * 0.64f), sw, StrokeCap.Round)
    drawLine(Label, Offset(w * 0.94f, h * 0.36f), Offset(w * 0.66f, h * 0.64f), sw, StrokeCap.Round)
}

@Composable
private fun PlusIcon(u: Dp) = Canvas(Modifier.size(u * 26)) {
    val w = size.minDimension * 0.09f
    drawLine(Label, Offset(0f, center.y), Offset(size.width, center.y), w)
    drawLine(Label, Offset(center.x, 0f), Offset(center.x, size.height), w)
}

@Composable
private fun MinusIcon(u: Dp) = Canvas(Modifier.size(u * 26)) {
    drawLine(Label, Offset(0f, center.y), Offset(size.width, center.y), size.minDimension * 0.09f)
}

@Composable
private fun Chevron(u: Dp, up: Boolean) = Canvas(Modifier.size(u * 30, u * 18)) {
    val w = size.height * 0.15f
    val p = Path()
    if (up) { p.moveTo(0f, size.height); p.lineTo(center.x, 0f); p.lineTo(size.width, size.height) }
    else { p.moveTo(0f, 0f); p.lineTo(center.x, size.height); p.lineTo(size.width, 0f) }
    drawPath(p, Label, style = Stroke(w, cap = StrokeCap.Round))
}

// ---------------------------------------------------------------- Setup / pairing

@Composable
fun SetupScreen(repairHost: String?, onDone: () -> Unit, onCancel: (() -> Unit)?) {
    val ctx = LocalContext.current
    val discovery = remember { Discovery(ctx) }
    val devices by discovery.devices.collectAsState()
    DisposableEffect(Unit) { discovery.start(); onDispose { discovery.stop() } }

    var manualIp by remember { mutableStateOf(Ctl.host ?: "") }
    var target by remember { mutableStateOf<Discovery.Dev?>(null) }
    var step by remember { mutableStateOf(0) } // 0 choose, 1 connecting, 2 enter code, 3 verifying
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    fun begin(d: Discovery.Dev) {
        target = d; step = 1; error = null; code = ""
        Ctl.startPairing(d.host) { err ->
            if (err == null) step = 2 else { error = err; step = 0 }
        }
    }

    LaunchedEffect(repairHost) {
        if (repairHost != null) begin(Discovery.Dev(Ctl.boxName ?: "Flowbox", repairHost))
    }

    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Control Flow", color = Label, fontSize = 32.sp, fontWeight = FontWeight.Bold)
        Box(Modifier.width(44.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Turq))
        when (step) {
            0 -> {
                Text("Elegí tu Flowbox", color = Label, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Text("El celular tiene que estar en el mismo Wi-Fi que el deco.", color = Fx.Sub, fontSize = 14.sp)
                if (devices.isEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Turq)
                        Spacer(Modifier.width(10.dp))
                        Text("Buscando decos en tu red…", color = Label)
                    }
                }
                for (d in devices) {
                    Column(
                        Modifier.fillMaxWidth().cardSurface(RoundedCornerShape(22.dp), 12.dp).clickable { begin(d) }.padding(18.dp)
                    ) {
                        Text(d.name, color = Label, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text(d.host, color = Fx.Sub, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("¿No aparece? Escribí la IP del deco:", color = Fx.Sub, fontSize = 14.sp)
                OutlinedTextField(
                    value = manualIp, onValueChange = { manualIp = it.trim() }, singleLine = true,
                    label = { Text("Ej: 192.168.0.25") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                FxButton("Conectar a esta IP", Modifier.fillMaxWidth(), primary = true, enabled = manualIp.isNotBlank()) {
                    begin(Discovery.Dev("Flowbox", manualIp))
                }
            }
            1 -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Turq)
                    Spacer(Modifier.width(12.dp))
                    Text("Conectando con ${target?.name}…", color = Label, fontSize = 17.sp)
                }
            }
            2, 3 -> {
                Text("Mirá la tele", color = Label, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                Text("Aparece un código de 6 caracteres. Escribilo acá:", color = Fx.Sub, fontSize = 14.sp)
                OutlinedTextField(
                    value = code,
                    onValueChange = { v -> code = v.uppercase().filter { it in "0123456789ABCDEF" }.take(6) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.headlineMedium.copy(letterSpacing = 6.sp, textAlign = TextAlign.Center),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                FxButton(
                    if (step == 3) "Vinculando…" else "Vincular", Modifier.fillMaxWidth().height(54.dp),
                    primary = true, enabled = code.length == 6 && step == 2, busy = step == 3,
                ) {
                    val t = target ?: return@FxButton
                    step = 3; error = null
                    Ctl.finishPairing(t.host, t.name, code) { err ->
                        if (err == null) onDone() else { error = err; step = 2 }
                    }
                }
                TextButton(onClick = { Ctl.cancelPairing(); step = 0 }) { Text("Elegir otro deco") }
            }
        }
        error?.let { StatusLine(it, Aviso.Tipo.Error) }
        if (onCancel != null && step != 3) {
            TextButton(onClick = onCancel) { Text("Volver al control") }
        }
    }
}


/* ---------------- Tele Samsung: botón para prenderla por Wi-Fi ---------------- */

/** Botón redondo arriba a la izquierda. Tocar = prender / apagar la tele. Mantener = configurar. */
@Composable
private fun TvButton() {
    val ctx = LocalContext.current
    val tv by Tv.saved.collectAsState()
    val on by Tv.isOn.collectAsState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val view = LocalView.current
    var pressed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    // estado de la tele cada pocos segundos, solo mientras la app está a la vista (con la app cerrada no consulta nada)
    LaunchedEffect(tv) { while (tv != null) { if (!busy && Ctl.isForeground) Tv.refresh(); delay(4000) } }
    val sc = pressScale(pressed)
    val lit by androidx.compose.animation.core.animateFloatAsState(if (on == true) 1f else 0f, label = "tvlit")
    Box(
        Modifier.size(46.dp)
            .graphicsLayer { scaleX = sc; scaleY = sc }
            .glow(Turq, lit * 0.9f, 1.25f)
            .keySurface(CircleShape, pressed)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = { pressed = true; tryAwaitRelease(); pressed = false },
                    onTap = {
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        if (Tv.saved.value == null) { UiState.showTv = true; return@detectTapGestures }
                        if (busy) return@detectTapGestures
                        busy = true
                        scope.launch {
                            val wasOn = Tv.refresh() == true
                            val wait = Aviso.mostrar(if (wasOn) "Apagando la tele…" else "Prendiendo la tele…", Aviso.Tipo.Espera)
                            val ok = if (wasOn) Tv.powerOff() else Tv.powerOn(wasOff = true)
                            busy = false
                            if (!ok) Aviso.mostrar(
                                if (wasOn) "No se apagó. Mantené apretado el botón TV y tocá Guardar con la tele prendida para vincularla."
                                else "Mandé la orden. Si no se prendió, mantené apretado el botón TV para revisar.",
                                Aviso.Tipo.Error,
                            ) else Aviso.ocultar(wait)
                        }
                    },
                    onLongPress = { view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); UiState.showTv = true },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = Turq, strokeWidth = 2.dp)
        else Canvas(Modifier.size(21.dp)) {
            val c = when { tv == null -> Fx.Sub.copy(alpha = 0.6f); on == true -> Turq; else -> Label }
            val w = size.width; val h = size.height
            drawRoundRect(c, topLeft = Offset(w * 0.04f, h * 0.12f), size = androidx.compose.ui.geometry.Size(w * 0.92f, h * 0.62f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.12f), style = androidx.compose.ui.graphics.drawscope.Stroke(width = w * 0.1f))
            drawLine(c, Offset(w * 0.3f, h * 0.9f), Offset(w * 0.7f, h * 0.9f), strokeWidth = w * 0.1f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
            drawLine(c, Offset(w * 0.5f, h * 0.74f), Offset(w * 0.5f, h * 0.9f), strokeWidth = w * 0.1f)
        }
    }
}

/** Configurar la tele: buscarla en la red (tiene que estar prendida) o cargar IP y MAC a mano. */
@Composable
private fun TvDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val saved by Tv.saved.collectAsState()
    var searching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<Tv.Found>?>(null) }
    var ip by remember { mutableStateOf(saved?.ip ?: "") }
    var mac by remember { mutableStateOf(saved?.mac ?: "") }
    var name by remember { mutableStateOf(saved?.name ?: "Tele Samsung") }
    var msg by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }

    fun pick(f: Tv.Found) { ip = f.ip; mac = f.mac; name = f.name; msg = if (f.mac.isBlank()) "Encontré «${f.name}», pero no informó su MAC. Escribila (Configuración → Soporte → Acerca de este TV) y tocá Guardar." else "Encontré «${f.name}». Tocá Guardar." }

    AlertDialog(
        modifier = DialogMod, shape = DialogShape, containerColor = Fx.Card, tonalElevation = 0.dp,
        onDismissRequest = onClose,
        title = { Text("Tele Samsung") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Este botón prende y apaga la tele por Wi-Fi.\n\n" +
                        "1. En la tele activá: Configuración → General → Red → Configuración experta → «Encender con dispositivo móvil».\n" +
                        "2. Con la tele PRENDIDA y en el mismo Wi-Fi que el celular, tocá «Buscar mi tele».",
                    color = Fx.Sub, fontSize = 13.sp,
                )
                Spacer(Modifier.height(10.dp))
                FxButton(
                    if (searching) "Buscando…" else "Buscar mi tele", Modifier.fillMaxWidth(),
                    primary = true, enabled = !searching, busy = searching,
                ) {
                    searching = true; results = null; msg = null
                    scope.launch {
                        val r = Tv.discover()
                        searching = false; results = r
                        if (r.size == 1) pick(r[0])
                        if (r.isEmpty()) msg = "No encontré ninguna tele. ¿Está prendida y en el mismo Wi-Fi? También podés escribir la IP."
                    }
                }
                results?.takeIf { it.size > 1 }?.forEach { f ->
                    Spacer(Modifier.height(8.dp))
                    CardRow(onClick = { pick(f) }) {
                        Dot(if (f.ip == ip) Turq else Fx.Sub)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.name, color = Label, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Text(f.ip, color = Fx.Sub, fontSize = 12.sp)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(ip, { ip = it.trim() }, label = { Text("IP de la tele") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                TextButton(onClick = {
                    msg = "Consultando…"
                    scope.launch {
                        val f = Tv.info(ip)
                        if (f != null) pick(f) else msg = "La tele no respondió en esa IP. Tiene que estar prendida."
                    }
                }) { Text("Leer datos desde esta IP") }
                OutlinedTextField(mac, { mac = it }, label = { Text("MAC de la tele") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("La MAC se completa sola al buscar. Si la tele está conectada por cable, usá la MAC de cable (Configuración → Soporte → Acerca de este TV).",
                    color = Fx.Sub, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                msg?.let { m ->
                    val tipo = when {
                        m.startsWith("ok:") -> Aviso.Tipo.Ok
                        m.startsWith("No ") || m.startsWith("La MAC") || m.startsWith("Falta") || m.startsWith("La tele no") -> Aviso.Tipo.Error
                        m.endsWith("…") -> Aviso.Tipo.Espera
                        else -> Aviso.Tipo.Info
                    }
                    StatusLine(m.removePrefix("ok:"), tipo, Modifier.padding(top = 10.dp))
                }
                if (saved != null) {
                    Spacer(Modifier.height(6.dp))
                    TextButton(enabled = !testing, onClick = {
                        testing = true; msg = "Mandando la orden de prender…"
                        scope.launch {
                            val ok = Tv.powerOn(); testing = false
                            msg = (if (ok) "ok:La tele respondió prendida." else "No prendió. Revisá que «Encender con dispositivo móvil» esté activado.") + "\n(" + Tv.lastLog + ")"
                        }
                    }) { Text(if (testing) "Probando…" else "Probar prender") }
                    var closeHome by remember { mutableStateOf(Tv.closeHome) }
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Cerrar el menú de inicio al prender", color = Label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text("La tele abre su barra de inicio al prenderse; la app la cierra sola en unos segundos.", color = Fx.Sub, fontSize = 12.sp)
                        }
                        androidx.compose.material3.Switch(
                            checked = closeHome,
                            onCheckedChange = { closeHome = it; Tv.closeHome = it },
                            colors = androidx.compose.material3.SwitchDefaults.colors(checkedTrackColor = Turq, checkedThumbColor = Fx.OnTurq),
                        )
                    }
                    TextButton(onClick = { Tv.forget(); ip = ""; mac = ""; msg = "Tele olvidada." }) { Text("Olvidar esta tele", color = Fx.Red) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val m = Tv.cleanMac(mac)
                when {
                    ip.isBlank() -> msg = "Falta la IP."
                    m == null -> msg = "La MAC no es válida (son 12 letras/números, ej. AA:BB:CC:11:22:33)."
                    else -> {
                        Tv.save(Tv.Found(ip, name, m))
                        testing = true
                        msg = "Guardada. Mirá la tele: si aparece un cartel pidiendo permiso, elegí «Permitir» con el control."
                        scope.launch {
                            val ok = Tv.pair(ip); testing = false
                            msg = if (ok) "ok:Tele vinculada. Ya podés apagarla con el control y probar el botón TV."
                                  else "Guardada, pero no se pudo vincular por red (¿la tele está prendida?). Igual se va a intentar prender por Wi-Fi."
                        }
                    }
                }
            }) { Text("Guardar") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cerrar") } },
    )
}
