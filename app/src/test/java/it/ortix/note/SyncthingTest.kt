// Da Ortix Calendario.
package it.ortix.note

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.omgodse.notally.R
import it.ortix.note.sync.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Riconoscimento di Syncthing: segnale, chiave, stati onesti. Il server finto risponde come Syncthing 2.1.7. */
class SyncthingTest {
    private val key = "chiave-finta-di-prova"
    private lateinit var server: HttpServer
    private val port get() = server.address.port
    private val requests = ArrayList<Triple<String, String, String?>>()

    private var folders = JSONArray("""[{"id":"cal","path":"/sdcard/Sync","type":"sendreceive","paused":false,"devices":[{"deviceID":"IO"},{"deviceID":"TABLET"}]}]""")
    private var connected = true
    private var missing = 0
    private var needHere = 0
    private val missingFor = HashMap<String, Int>()
    private val online = HashSet<String>()
    private var remote = "valid"
    private val known = HashMap<String, ByteArray>()

    @Before fun start() {
        server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.createContext("/") { x -> synchronized(this) { answer(x) } }
        server.start()
    }
    @After fun stop() = server.stop(0)

    private fun answer(x: HttpExchange) {
        val path = x.requestURI.path.removePrefix("/rest/")
        val sent = x.requestHeaders.getFirst("X-API-Key")
        requests += Triple(x.requestMethod, x.requestURI.toString(), sent)
        val q = (x.requestURI.query ?: "").split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
        val body: String? = when {
            path == "noauth/health" -> """{"status":"OK"}"""
            sent != key -> { x.sendResponseHeaders(403, -1); x.close(); return }
            path == "system/status" -> """{"myID":"IO"}"""
            path == "config/folders" -> folders.toString()
            path == "config/devices" -> """[{"deviceID":"IO","name":"Telefono"},{"deviceID":"TABLET","name":"Tablet di prova"}]"""
            path == "system/connections" -> """{"connections":{"TABLET":{"connected":$connected},"PC":{"connected":${"PC" in online}}}}"""
            path == "db/status" -> """{"state":"idle","error":"","needTotalItems":$needHere}"""
            path == "db/completion" -> (missingFor[q["device"]] ?: missing).let { n -> """{"completion":100,"needItems":$n,"needDeletes":0,"needBytes":${n * 9},"globalItems":3,"remoteState":"$remote"}""" }
            path == "db/file" -> known[q["file"]]?.let { b -> JSONObject().put("local", JSONObject().put("size", b.size).put("deleted", false).put("modified", OffsetDateTime.now().toString())
                .put("blocksHash", sha(sha(b)).let { Base64.getEncoder().encodeToString(it) })).toString() }
            else -> null
        }
        val out = (body ?: "No such object in the index").toByteArray()
        x.sendResponseHeaders(if (body == null) 404 else 200, out.size.toLong()); x.responseBody.use { it.write(out) }
    }
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    private val link get() = StLink(false, port, null, key)
    private val marked = Signals(Marker("cal"))
    private fun recent(text: String = "uno", age: Long = 5_000) = listOf(Recent("spesa/a.md", text.length.toLong(), System.currentTimeMillis() - age) { text.toByteArray() })
    private fun check(s: Signals = marked, path: String? = "/storage/emulated/0/Sync/Note", r: List<Recent> = recent(), l: StLink? = link) = Syncthing.check(s, path, r, l).also { v ->
        // Vale per ogni prova: mai uno stato positivo senza avviso sui file ignorati, e mai l'avviso a vuoto.
        val positive = v.state == StState.UPDATED || v.details.any { it.id == R.string.st_has_all }
        assertEquals("avviso in $v", positive, v.warning != null)
    }
    private fun know(text: String) { known["Note/spesa/a.md"] = text.toByteArray() }

    @Test fun `senza chiave conta solo il segnale e non si usa la rete`() {
        val v = check(l = null)
        assertEquals(StState.LINKED, v.state); assertFalse(v.confirmed)
        assertEquals(StState.NONE, check(Signals(), l = null).state)
        assertTrue(requests.isEmpty())
    }

    @Test fun `aggiornata solo se il dispositivo ha tutto e i file recenti sono noti`() {
        know("uno")
        val v = check()
        assertEquals(StState.UPDATED, v.state); assertEquals(listOf("Tablet di prova"), v.devices); assertTrue(v.confirmed)
        // Syncthing risponde ancora 100% ma non ha visto l'ultima modifica, della stessa lunghezza.
        assertEquals(StState.SYNCING, check(r = recent("due")).state)
        known.clear()
        assertEquals(StState.SYNCING, check().state)
        assertEquals("file ignorato da tempo", StState.LINKED, check(r = recent(age = 600_000)).state)
        assertTrue("solo letture", requests.all { it.first == "GET" })
    }

    @Test fun `sincronizzazione incompleta, in un verso e nell'altro`() {
        know("uno")
        missing = 2
        check().let { assertEquals(StState.SYNCING, it.state); assertEquals(listOf(Msg(R.string.st_missing_many, listOf(2), "Tablet di prova")), it.details) }
        connected = false; remote = "unknown"
        check().let { assertEquals("nulla si muove", StState.LINKED, it.state); assertEquals(Msg(R.string.st_offline_missing, listOf(2), "Tablet di prova"), it.details.single()) }
        missing = 0
        assertEquals("aveva già tutto", StState.UPDATED, check().state)
        connected = true; remote = "valid"; needHere = 1
        assertEquals(StState.SYNCING, check().state)
    }

    @Test fun `un dispositivo ha tutto e a un altro manca qualcosa`() {
        know("uno")
        folders.getJSONObject(0).getJSONArray("devices").put(JSONObject().put("deviceID", "PC"))
        missingFor["PC"] = 2; online += "PC"; connected = false
        check().let { assertEquals(StState.SYNCING, it.state); assertTrue(it.details.any { d -> d.id == R.string.st_has_all }); assertEquals(R.string.st_ignored, it.warning) }
    }

    @Test fun `in pausa, non accettata, non condivisa, sconosciuta`() {
        know("uno")
        remote = "notSharing"; check().let { assertEquals(StState.LINKED, it.state); assertEquals(R.string.st_not_accepted, it.details.single().id) }
        folders.getJSONObject(0).put("paused", true); assertEquals(StState.LINKED, check().state)
        folders.getJSONObject(0).put("paused", false).put("devices", JSONArray("""[{"deviceID":"IO"}]""")); assertEquals(StState.LINKED, check().state)
        // Un segnale rimasto da un vecchio collegamento non basta se Syncthing dice di non conoscere la cartella.
        assertEquals(StState.NONE, check(path = "/storage/emulated/0/Altra").state)
        assertEquals("nome simile", StState.NONE, check(path = "/storage/emulated/0/Sync2").state)
    }

    @Test fun `spento e chiave errata`() {
        val wrong = check(l = StLink(false, port, null, "un'altra-chiave"))
        assertEquals(StState.LINKED, wrong.state); assertEquals(StTrouble.WRONG_KEY, wrong.trouble); assertFalse(wrong.confirmed)
        assertThrows(WrongKey::class.java) { StClient.link(port, "un'altra-chiave") }
        val l = link
        server.stop(0)
        assertEquals(StState.OFF, check(l = l).state)
        assertThrows(java.io.IOException::class.java) { StClient.link(l.port, key) }
    }

    @Test fun `il primo contatto non manda la chiave`() {
        StClient.link(port, key)
        assertEquals("noauth/health" to null, requests.first().let { it.second.removePrefix("/rest/") to it.third })
        assertFalse(link.toString().contains(key))
    }

    @Test fun `segnale nella cartella superiore e identificativo`() {
        val top = Files.createTempDirectory("memoria").toFile(); val leaf = File(top, "Sync/Dentro/Calendario").apply { mkdirs() }
        assertFalse(Signals.above(leaf, top))
        File(top, "Sync/.stfolder").mkdir(); assertTrue(Signals.above(leaf, top))
        assertFalse("il segnale nella cartella stessa non è sopra", Signals.above(File(top, "Sync"), top))
        assertEquals("calendario", Signals.folderId("# This directory is a Syncthing folder marker.\n# Do not delete.\n\nfolderID: calendario\ncreated: 2026-12-25T09:40:00+01:00\n"))
        assertNull(Signals.folderId(""))
        assertTrue(Signals.incoming(".syncthing.a.ics.tmp")); assertTrue(Signals.conflict("a.sync-conflict-20261225-101010-ABCDEFG.ics"))
        top.deleteRecursively()
    }

    @Test fun `chiave da un'esportazione, solo quella`() {
        val xml = """<configuration><folder id="cal"><apikey>non-questa-qui</apikey></folder><gui enabled="true" tls="true"><address>127.0.0.1:8384</address><apikey>$key</apikey></gui></configuration>"""
        val zip = ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> for ((n, t) in listOf("key.pem" to "segreto", "config.xml" to xml)) { z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()) } } }.toByteArray()
        assertEquals(key, Syncthing.keyFromExport(zip.inputStream())); assertEquals(key, Syncthing.keyFromExport(xml.byteInputStream()))
        assertNull(Syncthing.keyFromExport("altro".byteInputStream()))
        assertNull(Syncthing.cleanKey("due parole qui")); assertEquals(key, Syncthing.cleanKey(" $key\n"))
    }
}
