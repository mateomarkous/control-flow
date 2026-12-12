package ar.mateo.controlflow

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Copia de seguridad: un archivo con todo lo que la app recuerda (deco vinculado y su certificado,
 * tele Samsung con su permiso, Chromecast, botones de apps, forma del botón flow, Play/Pausa, teclado y ajustes).
 * Se guarda donde quieras con el selector de Android (por ejemplo, tu Drive). No usa permisos ni corre en segundo plano.
 */
object Respaldo {
    private const val FORMATO = "control-flow-copia"
    private val ARCHIVOS = listOf("cfg", "tv", "cast", "ui")
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    fun nombreArchivo(): String = "Control Flow copia " + SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.US).format(Date()) + ".json"

    private fun valor(v: Any?): JsonObject? = when (v) {
        is String -> JsonObject(mapOf("t" to JsonPrimitive("s"), "v" to JsonPrimitive(v)))
        is Int -> JsonObject(mapOf("t" to JsonPrimitive("i"), "v" to JsonPrimitive(v)))
        is Long -> JsonObject(mapOf("t" to JsonPrimitive("l"), "v" to JsonPrimitive(v)))
        is Float -> JsonObject(mapOf("t" to JsonPrimitive("f"), "v" to JsonPrimitive(v)))
        is Boolean -> JsonObject(mapOf("t" to JsonPrimitive("b"), "v" to JsonPrimitive(v)))
        is Set<*> -> JsonObject(mapOf("t" to JsonPrimitive("ss"), "v" to JsonArray(v.filterIsInstance<String>().map { JsonPrimitive(it) })))
        else -> null
    }

    fun armar(ctx: Context): String {
        val prefs = linkedMapOf<String, JsonObject>()
        for (n in ARCHIVOS) {
            val m = linkedMapOf<String, JsonObject>()
            for ((k, v) in ctx.getSharedPreferences(n, Context.MODE_PRIVATE).all) valor(v)?.let { m[k] = it }
            prefs[n] = JsonObject(m)
        }
        val cert = File(ctx.filesDir, "client.p12").takeIf { it.exists() }?.readBytes()?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
        val o = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
            "formato" to JsonPrimitive(FORMATO),
            "version" to JsonPrimitive(1),
            "app" to JsonPrimitive("Control Flow"),
            "fecha" to JsonPrimitive(System.currentTimeMillis()),
            "datos" to JsonObject(prefs),
        )
        if (cert != null) o["certificado"] = JsonPrimitive(cert)
        return JsonObject(o).toString()
    }

    data class Resultado(val ok: Boolean, val texto: String)

    /** Aplica una copia: reemplaza todo lo guardado por lo del archivo y reconecta. Se llama en el hilo principal. */
    fun aplicar(ctx: Context, texto: String): Resultado {
        val malo = Resultado(false, "Ese archivo no es una copia de Control Flow.")
        val o = try { Json.parseToJsonElement(texto).jsonObject } catch (_: Exception) { return malo }
        if ((o["formato"] as? JsonPrimitive)?.content != FORMATO) return malo
        val datos = o["datos"] as? JsonObject ?: return malo
        // Revisar todo antes de tocar nada
        val cert = (o["certificado"] as? JsonPrimitive)?.content?.let {
            try {
                val b = Base64.decode(it, Base64.NO_WRAP)
                KeyStore.getInstance("PKCS12").load(b.inputStream(), CertStore.PASS)
                b
            } catch (_: Exception) { return Resultado(false, "La copia está dañada (el certificado del deco no se puede leer). No cambié nada.") }
        }
        val nuevos = linkedMapOf<String, Map<String, JsonObject>>()
        for (n in ARCHIVOS) {
            val m = datos[n] as? JsonObject ?: continue
            nuevos[n] = m.mapNotNull { (k, v) -> (v as? JsonObject)?.let { k to it } }.toMap()
        }
        if (nuevos.values.all { it.isEmpty() } && cert == null) return Resultado(false, "La copia está vacía. No cambié nada.")

        for ((n, m) in nuevos) {
            val e = ctx.getSharedPreferences(n, Context.MODE_PRIVATE).edit().clear()
            for ((k, v) in m) {
                val p = v["v"] ?: continue
                try {
                    when ((v["t"] as? JsonPrimitive)?.content) {
                        "s" -> e.putString(k, (p as JsonPrimitive).content)
                        "i" -> e.putInt(k, (p as JsonPrimitive).content.toInt())
                        "l" -> e.putLong(k, (p as JsonPrimitive).content.toLong())
                        "f" -> e.putFloat(k, (p as JsonPrimitive).content.toFloat())
                        "b" -> e.putBoolean(k, (p as JsonPrimitive).content.toBooleanStrict())
                        "ss" -> e.putStringSet(k, (p as JsonArray).map { (it as JsonPrimitive).content }.toSet())
                    }
                } catch (_: Exception) {}
            }
            e.commit()
        }
        if (cert != null) File(ctx.filesDir, "client.p12").writeBytes(cert)

        // Que la app use lo restaurado sin cerrarla
        Ctl.reloadAfterRestore()
        Tv.reload(ctx)
        CastCtl.disconnect()
        try { TvWidget.refreshAll(ctx); PowerWidget.refreshAll(ctx); BigWidget.refreshAll(ctx) } catch (_: Throwable) {}
        val botones = Ctl.shortcuts.value.size
        return Resultado(true, "Listo. Restauré el deco, la tele y $botones botones de apps.")
    }

    internal fun enMain(f: () -> Unit) { main.post(f) }
}

private val Shape24 = RoundedCornerShape(24.dp)

/** Ventana «Copia de seguridad» (se abre desde la ventana Conexión). */
@Composable
fun RespaldoDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    var msg by remember { mutableStateOf<Pair<String, Aviso.Tipo>?>(null) }
    var confirmar by remember { mutableStateOf(false) }
    fun avisar(t: String, tipo: Aviso.Tipo) = Respaldo.enMain { msg = t to tipo }

    val guardar = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val texto = try { Respaldo.armar(ctx) } catch (_: Exception) { null }
        if (texto == null) { msg = "No pude armar la copia." to Aviso.Tipo.Error; return@rememberLauncherForActivityResult }
        msg = "Guardando…" to Aviso.Tipo.Espera
        thread {
            try {
                ctx.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(texto.toByteArray()) }
                avisar("Copia guardada.", Aviso.Tipo.Ok)
            } catch (_: Exception) { avisar("No pude guardar la copia. Probá de nuevo.", Aviso.Tipo.Error) }
        }
    }
    val abrir = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        msg = "Leyendo la copia…" to Aviso.Tipo.Espera
        thread {
            val texto = try {
                ctx.contentResolver.openInputStream(uri)!!.use { s -> s.readBytes().takeIf { it.size < 2_000_000 }?.decodeToString() }
            } catch (_: Exception) { null }
            if (texto == null) { avisar("No pude leer ese archivo.", Aviso.Tipo.Error); return@thread }
            Respaldo.enMain {
                val r = try { Respaldo.aplicar(ctx, texto) } catch (_: Exception) { Respaldo.Resultado(false, "No pude restaurar esa copia.") }
                msg = r.texto to (if (r.ok) Aviso.Tipo.Ok else Aviso.Tipo.Error)
            }
        }
    }

    AlertDialog(
        modifier = Modifier.border(1.dp, Fx.CardEdge, Shape24), shape = Shape24, containerColor = Fx.Card, tonalElevation = 0.dp,
        onDismissRequest = onClose,
        title = { Text(if (confirmar) "Restaurar una copia" else "Copia de seguridad") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (!confirmar) {
                    Text(
                        "Guarda en un archivo todo lo que la app recuerda: el deco vinculado, la tele, el Chromecast, tus botones de apps y los ajustes. " +
                            "Si cambiás de celular o reinstalás, la restaurás desde acá y no tenés que vincular nada de nuevo.",
                        color = Fx.Sub, fontSize = 13.sp, lineHeight = 18.sp,
                    )
                    Text(
                        "El archivo lleva el permiso del deco y de la tele: guardalo en un lugar tuyo (por ejemplo, tu Drive) y no lo compartas.",
                        color = Fx.Sub, fontSize = 13.sp, lineHeight = 18.sp,
                    )
                    msg?.let { (t, k) -> StatusLine(t, k) }
                    FxButton("Guardar copia", Modifier.fillMaxWidth(), primary = true) { msg = null; guardar.launch(Respaldo.nombreArchivo()) }
                    FxButton("Restaurar", Modifier.fillMaxWidth()) { msg = null; confirmar = true }
                } else {
                    Text(
                        "Reemplaza el deco, la tele, el Chromecast, los botones de apps y los ajustes por los de la copia. Después la app se reconecta sola.",
                        color = Fx.Sub, fontSize = 13.sp, lineHeight = 18.sp,
                    )
                    FxButton("Elegir archivo", Modifier.fillMaxWidth(), primary = true) { confirmar = false; abrir.launch(arrayOf("*/*")) }
                    FxButton("Cancelar", Modifier.fillMaxWidth()) { confirmar = false }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Cerrar") } },
    )
}
