package ar.mateo.controlflow

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

/**
 * Íconos de las apps para los botones de accesos directos.
 * No se dibujan ni se descargan: se usan los íconos que Android ya tiene de las apps
 * instaladas en el celular (como hace cualquier pantalla de inicio). Si la app no está
 * instalada en el celular, el botón queda con su punto de color como antes.
 */
object AppIcons {
    /** Palabra del nombre o paquete de la tele → paquetes de la misma app en el celular. */
    private val phoneApps = listOf(
        listOf("netflix") to listOf("com.netflix.mediaclient"),
        listOf("youtube") to listOf("com.google.android.youtube"),
        listOf("disney") to listOf("com.disney.disneyplus"),
        listOf("prime", "amazon") to listOf("com.amazon.avod.thirdpartyclient", "com.amazon.avod"),
        listOf("hbo", "max", "wbd") to listOf("com.wbd.stream", "com.hbo.hbonow"),
        listOf("spotify") to listOf("com.spotify.music"),
        listOf("paramount", "cbs") to listOf("com.cbs.app", "com.cbs.ca"),
        listOf("apple") to listOf("com.apple.atve.android.appletv", "com.apple.atve.androidtv.appletv"),
        listOf("flow") to listOf("ar.com.flow.mobile", "com.flow.mobile", "ar.com.cablevision.flow"),
        listOf("star") to listOf("com.disney.starplus"),
        listOf("crunchyroll") to listOf("com.crunchyroll.crunchyroid"),
        listOf("twitch") to listOf("tv.twitch.android.app"),
    )

    private val cache = HashMap<String, ImageBitmap?>()

    fun forShortcut(ctx: Context, sc: Ctl.Shortcut): ImageBitmap? {
        val key = (sc.name + "|" + (sc.packageName() ?: "") + "|" + sc.link).lowercase()
        cache[key]?.let { return it }
        if (cache.containsKey(key)) return null
        val pm = ctx.packageManager
        val hit = phoneApps.firstOrNull { (words, _) -> words.any { key.contains(it) } }
        var bmp: ImageBitmap? = null
        // 1) la misma app que en la tele, si también existe en el celular con ese paquete
        val candidates = (listOfNotNull(sc.packageName()) + (hit?.second ?: emptyList())).distinct()
        for (p in candidates) {
            try {
                val d = pm.getApplicationIcon(p)
                bmp = d.toBitmap(96, 96).asImageBitmap()
                break
            } catch (_: PackageManager.NameNotFoundException) {
            } catch (_: Exception) {}
        }
        cache[key] = bmp
        return bmp
    }

    /** Quita emojis o símbolos del principio del nombre cuando ya se muestra el ícono real. */
    fun cleanName(name: String): String = name.trimStart { !it.isLetterOrDigit() }.ifBlank { name }
}
