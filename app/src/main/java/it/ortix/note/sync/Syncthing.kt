// Da Ortix Calendario, con i testi nelle risorse.
package it.ortix.note.sync

import android.content.Context
import com.omgodse.notally.R
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** Gli stati, con le stesse parole in tutte le app Ortix. Solo [UPDATED] può essere verde. */
enum class StState(val label: Int) {
    NONE(R.string.st_none),
    LINKED(R.string.st_linked),
    SYNCING(R.string.st_syncing),
    UPDATED(R.string.st_updated),
    OFF(R.string.st_off),
}

/**
 * Come collegare la cartella, se serve dirlo. La strada è Ortix, che ha Syncthing dentro;
 * un Syncthing esterno resta l'alternativa. Restituisce le frasi nell'ordine in cui si leggono.
 */
fun syncGuide(v: StView, ortix: Boolean, external: Boolean): List<Int> = when {
    v.state == StState.OFF -> listOf(R.string.st_help_off)
    v.marker || v.state != StState.NONE -> emptyList()
    else -> listOfNotNull(
        if (ortix) R.string.st_help_ortix_open else R.string.st_help_ortix_install,
        R.string.st_help_ortix_steps,
        R.string.st_help_external,
        R.string.st_help_above.takeIf { external && !v.confirmed },
    )
}

/** Una frase da tradurre, con l'eventuale nome del dispositivo davanti. */
data class Msg(val id: Int, val args: List<Any> = emptyList(), val device: String? = null) {
    fun text(c: Context) = (device?.let { "$it: " } ?: "") + c.getString(id, *args.toTypedArray())
}

enum class StTrouble { WRONG_KEY, NEW_CERTIFICATE }

/** Ciò che l'app può dire, e da che cosa lo sa. [marker]: c'è il segnale. [confirmed]: lo ha detto Syncthing. */
data class StView(
    val state: StState = StState.NONE,
    val devices: List<String> = emptyList(),
    val details: List<Msg> = emptyList(),
    val marker: Boolean = false,
    val confirmed: Boolean = false,
    val trouble: StTrouble? = null,
    /** I dettagli dicono di un dispositivo che «ha tutto», anche se lo stato è un altro. */
    val someHasAll: Boolean = false,
) {
    /** Da mostrare sempre accanto a ciò che dà i file per arrivati: Syncthing conta come ricevuti anche i file ignorati là. */
    val warning get(): Int? = R.string.st_ignored.takeIf { state == StState.UPDATED || someHasAll }

    fun title(c: Context) = c.getString(state.label) + if (state == StState.UPDATED) " " + devices.joinToString(", ") else ""
}

/** Il segnale `.stfolder`. [folderId] c'è solo se scritto nel segnale (Syncthing recenti). [above]: in una cartella superiore. */
data class Marker(val folderId: String?, val above: Boolean = false)

/** Ciò che si vede nella cartella senza chiedere nulla a Syncthing. */
data class Signals(val marker: Marker? = null, val versions: Boolean = false, val incoming: Int = 0, val conflicts: Int = 0) {
    companion object {
        const val MARKER = ".stfolder"
        const val VERSIONS = ".stversions"

        fun incoming(name: String) = (name.startsWith(".syncthing.") || name.startsWith("~syncthing~")) && name.endsWith(".tmp")
        fun conflict(name: String) = name.contains(".sync-conflict-")

        fun folderId(text: String): String? =
            text.lineSequence().firstOrNull { it.startsWith("folderID:") }?.substringAfter(':')?.trim()?.takeIf { it.isNotEmpty() }

        /** Cerca il segnale sopra [folder], fino a [top] compresa. Android può nasconderlo: non trovarlo non prova che manchi. */
        fun above(folder: File, top: File): Boolean {
            var f = folder
            while (f != top) {
                f = f.parentFile ?: return false
                if (runCatching { File(f, MARKER).exists() }.getOrDefault(false)) return true
            }
            return false
        }
    }
}

/** Uno dei file cambiati per ultimi, da confrontare con quello che Syncthing conosce. */
class Recent(val path: String, val size: Long, val modified: Long, val read: () -> ByteArray?)

/** Come raggiungere Syncthing su questo telefono. La chiave non compare mai in [toString]. */
class StLink(val https: Boolean, val port: Int, val certificate: String?, val key: String) {
    override fun toString() = "StLink(porta $port)"
}

class WrongKey : IOException("Chiave non accettata")
class NewCertificate : IOException("Certificato diverso da quello conosciuto")

/** Letture dall'API di Syncthing su 127.0.0.1. Nessun'altra destinazione, nessuna scrittura, nessuna redirezione. */
class StClient(private val https: Boolean, private val port: Int, private val certificate: String?, private val key: String?) {
    constructor(l: StLink) : this(l.https, l.port, l.certificate, l.key)

    var seen: String? = null; private set

    /** Null se l'oggetto non esiste (404). */
    private fun get(path: String, vararg query: Pair<String, String>): String? {
        val q = query.joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }
        val url = URL(if (https) "https" else "http", HOST, port, "/rest/$path" + if (q.isEmpty()) "" else "?$q")
        val c = url.openConnection(Proxy.NO_PROXY) as HttpURLConnection
        var changed = false
        try {
            c.connectTimeout = 2000; c.readTimeout = 5000
            c.instanceFollowRedirects = false; c.useCaches = false
            if (c is HttpsURLConnection) {
                // Il certificato di Syncthing è autofirmato: vale la sua impronta, non un'autorità.
                val trust = object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = throw CertificateException()
                    override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) {
                        val print = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded).joinToString("") { "%02x".format(it) }
                        seen = print
                        // Con la chiave in mano serve un'impronta già nota; senza chiave si guarda soltanto.
                        if (if (certificate == null) key != null else certificate != print) { changed = true; throw CertificateException("impronta diversa") }
                    }
                    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
                }
                c.sslSocketFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory
                c.setHostnameVerifier { _, _ -> true }
            }
            if (key != null) c.setRequestProperty("X-API-Key", key)
            return when (val code = c.responseCode) {
                200 -> c.inputStream.use { it.readUpTo(MAX) }.toString(Charsets.UTF_8)
                401, 403 -> throw WrongKey()
                404 -> null
                else -> throw IOException("Risposta $code")
            }
        } catch (e: IOException) {
            throw if (changed) NewCertificate() else e
        } finally {
            c.disconnect()
        }
    }

    private fun obj(path: String, vararg q: Pair<String, String>) = parse(path, *q) as? JSONObject
    private fun list(path: String) = (parse(path) as? JSONArray)?.let { a -> List(a.length()) { a.getJSONObject(it) } } ?: throw IOException("Risposta inattesa")
    private fun parse(path: String, vararg q: Pair<String, String>): Any? = try {
        get(path, *q)?.let { JSONTokener(it).nextValue() }
    } catch (_: org.json.JSONException) { throw IOException("Risposta inattesa") }

    fun alive() = obj("noauth/health")?.optString("status") == "OK"
    fun me() = obj("system/status")?.optString("myID")?.ifEmpty { null } ?: throw IOException("Risposta inattesa")
    fun folders() = list("config/folders")
    fun devices() = list("config/devices").associate { it.getString("deviceID") to it.optString("name").ifEmpty { it.getString("deviceID").take(7) } }
    fun connected() = obj("system/connections")?.optJSONObject("connections")?.let { c -> c.keys().asSequence().filter { c.getJSONObject(it).optBoolean("connected") }.toSet() } ?: emptySet()
    fun status(folder: String) = obj("db/status", "folder" to folder) ?: throw IOException("Risposta inattesa")
    fun completion(folder: String, device: String) = obj("db/completion", "folder" to folder, "device" to device)
    fun file(folder: String, path: String) = obj("db/file", "folder" to folder, "file" to path)

    companion object {
        const val HOST = "127.0.0.1"
        const val PORT = 8384
        private const val MAX = 8 shl 20

        /** Primo contatto, senza chiave: trova Syncthing e ne annota il certificato. Poi prova la chiave. */
        fun link(port: Int, key: String): StLink {
            val link = try {
                val c = StClient(true, port, null, null)
                if (!c.alive()) throw IOException("Non è Syncthing")
                StLink(true, port, c.seen, key)
            } catch (e: ConnectException) {
                throw e
            } catch (_: IOException) {
                if (!StClient(false, port, null, null).alive()) throw IOException("Non è Syncthing")
                StLink(false, port, null, key)
            }
            StClient(link).me()
            return link
        }
    }
}

private fun InputStream.readUpTo(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(16384)
    while (true) {
        val n = read(buffer)
        if (n < 0) return out.toByteArray()
        out.write(buffer, 0, n)
        if (out.size() > max) throw IOException("Contenuto troppo grande")
    }
}

object Syncthing {
    /** Una chiave API plausibile, ripulita dagli spazi della copia. */
    fun cleanKey(text: String): String? = text.trim().takeIf { t -> t.length in 8..256 && t.all { it in '!'..'~' } }

    /** Lo stesso posto può essere scritto in più modi: `/sdcard` è la memoria interna. */
    fun normal(path: String): String {
        var p = path.trimEnd('/')
        for (alias in listOf("/sdcard", "/mnt/sdcard", "/storage/self/primary", "/storage/emulated/legacy"))
            if (p == alias || p.startsWith("$alias/")) p = "/storage/emulated/0" + p.removePrefix(alias)
        return p
    }

    /** La cartella di Syncthing che contiene [path], e il percorso di [path] al suo interno. */
    private fun match(folders: List<JSONObject>, path: String?, id: String?): Pair<JSONObject, String>? {
        if (path == null) return folders.firstOrNull { id != null && it.getString("id") == id }?.let { it to "" }
        val p = normal(path)
        return folders.map { it to normal(it.optString("path")) }
            .filter { (_, f) -> f.isNotEmpty() && (p.equals(f, true) || p.startsWith("$f/", true)) }
            .maxByOrNull { it.second.length }
            ?.let { (o, f) -> o to p.drop(f.length).trimStart('/').let { r -> if (r.isEmpty()) "" else "$r/" } }
    }

    /** L'impronta che Syncthing dà a un file di un solo blocco. Sopra 128 KiB si confrontano dimensione e data. */
    private fun same(r: Recent, local: JSONObject): Boolean {
        if (local.optBoolean("deleted") || local.optLong("size") != r.size) return false
        val hash = local.optString("blocksHash")
        if (r.size in 1..(128 shl 10) && hash.isNotEmpty() && hash != "null") {
            val bytes = r.read() ?: return false
            val sha = { b: ByteArray -> MessageDigest.getInstance("SHA-256").digest(b) }
            return Base64.getEncoder().encodeToString(sha(sha(bytes))) == hash
        }
        return runCatching { java.time.OffsetDateTime.parse(local.getString("modified")).toEpochSecond() == r.modified / 1000 }.getOrDefault(false)
    }

    private fun items(n: Int, device: String? = null) = if (n == 1) Msg(R.string.st_missing_one, emptyList(), device) else Msg(R.string.st_missing_many, listOf(n), device)

    /** Lo stato da mostrare. Senza [link] non si usa la rete. */
    fun check(signals: Signals, path: String?, recent: List<Recent>, link: StLink?, now: Long = System.currentTimeMillis()): StView {
        val marker = signals.marker != null
        val base = StView(if (marker) StState.LINKED else StState.NONE, marker = marker)
        if (link == null) return base
        return try {
            ask(StClient(link), signals, path, recent, now).copy(marker = marker, confirmed = true)
        } catch (_: WrongKey) {
            base.copy(details = listOf(Msg(R.string.st_wrong_key)), trouble = StTrouble.WRONG_KEY)
        } catch (_: NewCertificate) {
            base.copy(details = listOf(Msg(R.string.st_new_certificate)), trouble = StTrouble.NEW_CERTIFICATE)
        } catch (_: IOException) {
            base.copy(state = StState.OFF)
        } catch (_: org.json.JSONException) {
            base.copy(state = StState.OFF)
        }
    }

    private fun ask(c: StClient, signals: Signals, path: String?, recent: List<Recent>, now: Long): StView {
        val (folder, inside) = match(c.folders(), path, signals.marker?.folderId) ?: return StView(StState.NONE, details = listOf(
            if (signals.marker != null) Msg(R.string.st_unknown_marker) else Msg(R.string.st_unknown)))
        fun linked(vararg d: Msg) = StView(StState.LINKED, details = d.toList())
        if (folder.optBoolean("paused")) return linked(Msg(R.string.st_paused))
        val id = folder.getString("id")
        val me = c.me()
        val others = folder.getJSONArray("devices").let { a -> List(a.length()) { a.getJSONObject(it).getString("deviceID") } } - me
        if (others.isEmpty()) return linked(Msg(R.string.st_alone))
        val names = c.devices()

        // Prima i file, poi le percentuali: se un file è noto, la percentuale chiesta dopo ne tiene conto.
        val unknown = recent.filter { r -> c.file(id, inside + r.path)?.optJSONObject("local")?.let { same(r, it) } != true }
        val status = c.status(id)
        val error = status.optString("error").ifEmpty { status.optString("watchError") }
        if (status.optString("state") == "error") return linked(Msg(R.string.st_error, listOf(error)))
        val connected = c.connected()
        val receiving = status.optInt("needTotalItems")
        val notes = ArrayList<Msg>()
        val done = ArrayList<String>()
        var moving = false
        var hasAll = false
        for (d in others) {
            val name = names[d] ?: d.take(7)
            val r = c.completion(id, d)
            val missing = r?.let { it.optInt("needItems") + it.optInt("needDeletes") } ?: -1
            val on = d in connected
            when {
                r == null || r.optString("remoteState") == "notSharing" -> notes += Msg(R.string.st_not_accepted, device = name)
                r.optString("remoteState") == "paused" -> notes += Msg(R.string.st_device_paused, device = name)
                missing == 0 && r.optLong("needBytes") == 0L && (r.optInt("globalItems") > 0 || on) -> { done += name; if (!on) { hasAll = true; notes += Msg(R.string.st_has_all, device = name) } }
                on -> { moving = true; notes += items(missing, name) }
                missing > 0 -> notes += if (missing == 1) Msg(R.string.st_offline_missing_one, device = name) else Msg(R.string.st_offline_missing, listOf(missing), name)
                else -> notes += Msg(R.string.st_never_connected, device = name)
            }
        }
        if (receiving > 0) notes.add(0, if (receiving == 1) Msg(R.string.st_here_missing_one) else Msg(R.string.st_here_missing, listOf(receiving)))
        if (folder.optString("type") == "receiveonly") notes += Msg(R.string.st_receive_only)
        val fresh = unknown.filter { now - it.modified < 120_000 }
        return when {
            unknown.size > fresh.size -> StView(StState.LINKED, details = listOf(Msg(R.string.st_unknown_files)) + notes)
            receiving > 0 && connected.any { it in others } -> StView(StState.SYNCING, details = notes)
            fresh.isNotEmpty() -> StView(StState.SYNCING, details = listOf(Msg(R.string.st_reading)) + notes)
            moving -> StView(StState.SYNCING, details = notes)
            receiving == 0 && done.isNotEmpty() -> StView(StState.UPDATED, done, notes)
            else -> StView(StState.LINKED, details = notes)
        }.copy(someHasAll = hasAll)
    }

    /** Solo la chiave API da un'esportazione scelta dall'utente. Il resto (chiavi private comprese) non viene né tenuto né mostrato. */
    fun keyFromExport(input: InputStream): String? {
        val s = input.buffered()
        s.mark(4)
        val zip = s.read() == 'P'.code && s.read() == 'K'.code
        s.reset()
        val text = if (!zip) s.readUpTo(4 shl 20) else ZipInputStream(s).use { z ->
            generateSequence { z.nextEntry }.firstOrNull { it.name.substringAfterLast('/') == "config.xml" }?.let { z.readUpTo(4 shl 20) }
        }
        val gui = text?.toString(Charsets.UTF_8)?.let { Regex("<gui[ >].*?</gui>", RegexOption.DOT_MATCHES_ALL).find(it)?.value } ?: return null
        return Regex("<apikey>([^<]*)</apikey>").find(gui)?.groupValues?.get(1)?.let(::cleanKey)
    }
}
