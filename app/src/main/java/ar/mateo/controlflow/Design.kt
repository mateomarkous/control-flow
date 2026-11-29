package ar.mateo.controlflow

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.border

/**
 * Lenguaje visual compartido (mismo estilo que la app Casa, con los colores de Flow):
 * fondo casi negro, tarjetas con degradé y sombra profunda, teclas con brillo superior,
 * animaciones con resorte al apretar y el turquesa de Flow como color de acento.
 */
object Fx {
    val Bg = Color(0xFF0A0A0B)
    val Card = Color(0xFF131315)
    val CardTop = Color(0xFF1B1B1E)
    val Key = Color(0xFF202225)
    val KeyTop = Color(0xFF2B2D31)
    val KeyPressed = Color(0xFF35383D)
    val Line = Color(0xFF2A2B2F)
    val Text = Color(0xFFF2F2F3)
    val Sub = Color(0xFF8E8E96)
    val Turq = Color(0xFF6DD3CF)
    val TurqTop = Color(0xFF86E0DC)
    val TurqDeep = Color(0xFF4FB9B5)
    val OnTurq = Color(0xFF0F2E2D)
    val Green = Color(0xFF3DDC84)
    val Amber = Color(0xFFF2B33D)
    val Red = Color(0xFFFF6B6B)
    val Edge = Brush.verticalGradient(listOf(Color(0x26FFFFFF), Color(0x05FFFFFF)))
    val CardEdge = Brush.verticalGradient(listOf(Color(0x18FFFFFF), Color(0x00FFFFFF)))
}

/** Escala con resorte al apretar. */
@Composable
fun pressScale(pressed: Boolean, down: Float = 0.92f): Float {
    val s by animateFloatAsState(if (pressed) down else 1f, spring(dampingRatio = 0.55f, stiffness = 700f), label = "press")
    return s
}

/** Superficie de tecla: sombra, degradé y borde de luz arriba. */
fun Modifier.keySurface(
    shape: Shape,
    pressed: Boolean,
    top: Color = Fx.KeyTop,
    bottom: Color = Fx.Key,
    pressedColor: Color = Fx.KeyPressed,
    elevation: Dp = 10.dp,
): Modifier = this
    .shadow(if (pressed) 2.dp else elevation, shape, ambientColor = Color.Black, spotColor = Color.Black)
    .clip(shape)
    .background(if (pressed) SolidColor(pressedColor) else Brush.verticalGradient(listOf(top, bottom)))
    .border(1.dp, Fx.Edge, shape)

/** Tarjeta grande (cuerpo del control, paneles). */
fun Modifier.cardSurface(shape: Shape, elevation: Dp = 20.dp): Modifier = this
    .shadow(elevation, shape, ambientColor = Color.Black, spotColor = Color.Black)
    .clip(shape)
    .background(Brush.verticalGradient(listOf(Fx.CardTop, Fx.Card)))
    .border(1.dp, Fx.CardEdge, shape)

/** Halo de luz alrededor (para lo que está "prendido" o es protagonista). */
fun Modifier.glow(color: Color, strength: Float = 1f, spread: Float = 1.35f): Modifier = this.drawBehind {
    if (strength <= 0f) return@drawBehind
    drawCircle(
        Brush.radialGradient(listOf(color.copy(alpha = 0.32f * strength), Color.Transparent), center = center, radius = size.minDimension / 2 * spread),
        radius = size.minDimension / 2 * spread,
    )
}
