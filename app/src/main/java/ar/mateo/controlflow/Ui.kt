package ar.mateo.controlflow

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Avisos dentro de la app (en lugar de los carteles grises de Android): una píldora con ícono que baja
 * debajo de la barra de arriba y se va sola. Con la app cerrada (widget, acceso rápido) se usa el cartel de Android.
 */
object Aviso {
    enum class Tipo { Info, Espera, Ok, Error }
    data class Msg(val texto: String, val tipo: Tipo, val id: Long)
    val actual = MutableStateFlow<Msg?>(null)
    private var seq = 0L

    /** Muestra un aviso y devuelve su id (para sacarlo antes con [ocultar]). */
    @Synchronized fun mostrar(texto: String, tipo: Tipo = Tipo.Info): Long {
        val m = Msg(texto, tipo, ++seq); actual.value = m; return m.id
    }
    fun ocultar(id: Long) { if (actual.value?.id == id) actual.value = null }
}

@Composable
fun AvisoHost(modifier: Modifier = Modifier) {
    val msg by Aviso.actual.collectAsState()
    // el último aviso queda guardado para que se vea mientras se va (sin escribir estado al dibujar)
    val last = remember { arrayOfNulls<Aviso.Msg>(1) }
    msg?.let { last[0] = it }
    LaunchedEffect(msg?.id) {
        val m = msg ?: return@LaunchedEffect
        if (m.tipo == Aviso.Tipo.Espera) { delay(15_000); Aviso.ocultar(m.id); return@LaunchedEffect }
        delay(if (m.tipo == Aviso.Tipo.Error) 4500 else 2600)
        Aviso.ocultar(m.id)
    }
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(
            visible = msg != null,
            enter = fadeIn() + slideInVertically { -it / 2 },
            exit = fadeOut() + slideOutVertically { -it / 2 },
        ) {
            val m = last[0] ?: return@AnimatedVisibility
            val shape = RoundedCornerShape(24.dp)
            Row(
                Modifier.padding(horizontal = 20.dp).widthIn(max = 460.dp).heightIn(min = 48.dp)
                    .cardSurface(shape, 16.dp)
                    .pointerInput(m.id) { detectTapGestures(onTap = { Aviso.ocultar(m.id) }) }
                    .padding(start = 10.dp, end = 18.dp, top = 9.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val c = when (m.tipo) { Aviso.Tipo.Ok -> Fx.Green; Aviso.Tipo.Error -> Fx.Red; else -> Fx.Turq }
                Box(Modifier.size(30.dp).clip(CircleShape).background(c.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                    when (m.tipo) {
                        Aviso.Tipo.Espera -> CircularProgressIndicator(Modifier.size(16.dp), color = c, strokeWidth = 2.dp)
                        Aviso.Tipo.Ok -> CheckIcon(c, 15.dp)
                        Aviso.Tipo.Error -> AlertIcon(c, 15.dp)
                        Aviso.Tipo.Info -> InfoIcon(c, 15.dp)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Text(m.texto, color = Fx.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium, lineHeight = 19.sp)
            }
        }
    }
}

/** Botón con relieve (el mismo de las teclas del control). primary = turquesa de Flow. */
@Composable
fun FxButton(
    text: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    danger: Boolean = false,
    busy: Boolean = false,
    icon: (@Composable (Color) -> Unit)? = null,
    onClick: () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val click by rememberUpdatedState(onClick)
    val view = LocalView.current
    val shape = RoundedCornerShape(16.dp)
    val sc = pressScale(pressed, 0.96f)
    val fg = when { primary -> Fx.OnTurq; danger -> Fx.Red; else -> Fx.Text }
    Row(
        modifier.heightIn(min = 46.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .graphicsLayer { scaleX = sc; scaleY = sc }
            .keySurface(
                shape, pressed,
                top = if (primary) Fx.TurqTop else Fx.KeyTop,
                bottom = if (primary) Fx.Turq else Fx.Key,
                pressedColor = if (primary) Fx.TurqDeep else Fx.KeyPressed,
                elevation = 6.dp,
            )
            .pointerInput(enabled) {
                if (enabled) detectTapGestures(
                    onPress = { pressed = true; tryAwaitRelease(); pressed = false },
                    onTap = { view.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); click() },
                )
            }
            .padding(horizontal = 18.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (busy) { CircularProgressIndicator(Modifier.size(16.dp), color = fg, strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)) }
        else if (icon != null) { icon(fg); Spacer(Modifier.width(8.dp)) }
        Text(text, color = fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
    }
}

/** Línea de estado con ícono dibujado: ok (verde), error (rojo), espera (ruedita) o neutra. */
@Composable
fun StatusLine(text: String, tipo: Aviso.Tipo, modifier: Modifier = Modifier) {
    val c = when (tipo) { Aviso.Tipo.Ok -> Fx.Green; Aviso.Tipo.Error -> Fx.Red; else -> Fx.Turq }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(22.dp).clip(CircleShape).background(c.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            when (tipo) {
                Aviso.Tipo.Espera -> CircularProgressIndicator(Modifier.size(12.dp), color = c, strokeWidth = 1.5.dp)
                Aviso.Tipo.Ok -> CheckIcon(c, 11.dp)
                Aviso.Tipo.Error -> CrossIcon(c, 10.dp)
                Aviso.Tipo.Info -> InfoIcon(c, 11.dp)
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(text, color = if (tipo == Aviso.Tipo.Info || tipo == Aviso.Tipo.Espera) Fx.Text else c, fontSize = 13.sp, lineHeight = 18.sp)
    }
}

/** Fila tocable en forma de tarjeta (resultados de búsqueda, opciones). */
@Composable
fun CardRow(modifier: Modifier = Modifier, onClick: () -> Unit, content: @Composable RowScope.() -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val click by rememberUpdatedState(onClick)
    val sc = pressScale(pressed, 0.97f)
    Row(
        modifier.fillMaxWidth().graphicsLayer { scaleX = sc; scaleY = sc }
            .keySurface(RoundedCornerShape(16.dp), pressed, elevation = 6.dp)
            .pointerInput(Unit) { detectTapGestures(onPress = { pressed = true; tryAwaitRelease(); pressed = false }, onTap = { click() }) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

// ---- Íconos dibujados (en lugar de símbolos de texto como ✓ ✗ ⌫ ⏎ ■ •)
@Composable
fun CheckIcon(c: Color, s: Dp) = Canvas(Modifier.size(s)) {
    val w = size.width; val h = size.height
    val p = Path().apply { moveTo(w * 0.12f, h * 0.55f); lineTo(w * 0.4f, h * 0.82f); lineTo(w * 0.9f, h * 0.2f) }
    drawPath(p, c, style = Stroke(width = w * 0.17f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

@Composable
fun CrossIcon(c: Color, s: Dp) = Canvas(Modifier.size(s)) {
    val w = size.width; val sw = w * 0.18f
    drawLine(c, Offset(w * 0.15f, w * 0.15f), Offset(w * 0.85f, w * 0.85f), sw, StrokeCap.Round)
    drawLine(c, Offset(w * 0.85f, w * 0.15f), Offset(w * 0.15f, w * 0.85f), sw, StrokeCap.Round)
}

@Composable
fun AlertIcon(c: Color, s: Dp) = Canvas(Modifier.size(s)) {
    val w = size.width; val h = size.height
    drawLine(c, Offset(w * 0.5f, h * 0.12f), Offset(w * 0.5f, h * 0.6f), w * 0.17f, StrokeCap.Round)
    drawCircle(c, radius = w * 0.1f, center = Offset(w * 0.5f, h * 0.88f))
}

@Composable
fun InfoIcon(c: Color, s: Dp) = Canvas(Modifier.size(s)) {
    val w = size.width; val h = size.height
    drawCircle(c, radius = w * 0.1f, center = Offset(w * 0.5f, h * 0.14f))
    drawLine(c, Offset(w * 0.5f, h * 0.42f), Offset(w * 0.5f, h * 0.88f), w * 0.17f, StrokeCap.Round)
}

/** Borrar (una flecha-etiqueta con una cruz adentro). */
@Composable
fun BackspaceIcon(c: Color, s: Dp) = Canvas(Modifier.size(s * 1.25f, s)) {
    val w = size.width; val h = size.height; val sw = h * 0.1f
    val p = Path().apply {
        moveTo(w * 0.3f, h * 0.15f); lineTo(w * 0.94f, h * 0.15f); lineTo(w * 0.94f, h * 0.85f)
        lineTo(w * 0.3f, h * 0.85f); lineTo(w * 0.04f, h * 0.5f); close()
    }
    drawPath(p, c, style = Stroke(width = sw, join = StrokeJoin.Round))
    drawLine(c, Offset(w * 0.5f, h * 0.36f), Offset(w * 0.72f, h * 0.64f), sw, StrokeCap.Round)
    drawLine(c, Offset(w * 0.72f, h * 0.36f), Offset(w * 0.5f, h * 0.64f), sw, StrokeCap.Round)
}

/** Lupa. */
@Composable
fun SearchIcon(c: Color, s: Dp) = Canvas(Modifier.size(s)) {
    val w = size.width; val sw = w * 0.13f
    drawCircle(c, radius = w * 0.3f, center = Offset(w * 0.42f, w * 0.42f), style = Stroke(sw))
    drawLine(c, Offset(w * 0.64f, w * 0.64f), Offset(w * 0.9f, w * 0.9f), sw, StrokeCap.Round)
}

/** Cuadradito de «cortar». */
@Composable
fun StopIcon(c: Color, s: Dp) = Canvas(Modifier.size(s)) {
    drawRoundRect(c, topLeft = Offset(size.width * 0.12f, size.height * 0.12f),
        size = androidx.compose.ui.geometry.Size(size.width * 0.76f, size.height * 0.76f),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.width * 0.16f))
}

/** Puntito de color para filas (en lugar de «•»). */
@Composable
fun Dot(c: Color, s: Dp = 8.dp) = Box(Modifier.size(s).clip(CircleShape).background(c))

