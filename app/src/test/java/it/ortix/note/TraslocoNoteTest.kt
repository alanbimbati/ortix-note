package it.ortix.note

import it.ortix.centro.Trasloco
import it.ortix.note.core.*
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files

/** File su disco, come li vede il trasferimento. */
private class Disco(private val root: File) : Trasloco.Albero {
    override fun elenco(): Map<String, Long> = root.walkTopDown().filter { it.isFile }.associate { it.relativeTo(root).path to it.length() }
    override fun leggi(percorso: String) = File(root, percorso).inputStream()
    override fun crea(percorso: String) = File(root, percorso).also { check(!it.exists()); it.parentFile!!.mkdirs() }.outputStream()
    override fun rinomina(percorso: String, nome: String) { val f = File(root, percorso); val t = File(f.parentFile, nome); check(!t.exists() && f.renameTo(t)) }
    override fun elimina(percorso: String) { File(root, percorso).delete() }
}

private fun sposta(da: File, a: File, scelte: Map<String, Trasloco.Scelta> = emptyMap()) {
    a.mkdirs()
    Trasloco.copia(Disco(da), Disco(a), Trasloco.piano(Disco(da), Disco(a)), scelte)
    assertEquals(emptyList<String>(), Trasloco.mancanti(Disco(da), Disco(a), scelte))
}

/** Spostamento della cartella delle note (ORTIX-102), solo con note finte. */
class TraslocoNoteTest {
    private fun temp(name: String) = Files.createTempDirectory("ortix-102-$name").toFile().apply { deleteOnExit() }
    private fun md(root: File) = root.walkTopDown().filter { it.isFile && !it.path.contains("/.st") }.associate { it.relativeTo(root).path to it.readText() }.toSortedMap()
    private fun texts(engine: Engine, index: Index) = index.all().map { it.path!! to MdDoc.parse(it.text).text }.toMap()

    @Test fun `si sposta, si cambia di nuovo e le note restano una sola`() {
        val old = temp("vecchia"); val new = temp("nuova"); val third = temp("terza")
        val index = MemoryIndex()
        val engine = Engine(index).also { it.folder = DiskFolder(old) }
        engine.push(engine.create(Edit(title = "Spesa", text = "latte"), false))
        engine.push(engine.create(Edit(title = "Idee", text = "una"), false))
        engine.scan()
        val before = md(old)
        File(new, "Spesa.md").writeText("un'altra spesa")
        val choice = mapOf("Spesa.md" to Trasloco.Scelta.ENTRAMBE)
        sposta(old, new, choice)
        engine.use(DiskFolder(new), false)
        engine.scan()
        assertEquals(3, index.all().size)
        assertEquals(before, md(old))
        assertEquals("un'altra spesa", File(new, "Spesa.md").readText())
        // Un cambio successivo, verso una cartella vuota.
        sposta(new, third)
        engine.use(DiskFolder(third), false)
        engine.scan()
        assertEquals(md(new), md(third))
        assertEquals(3, index.all().size)
    }

    private inner class Node(val name: String, val gui: Int, val port: Int) {
        val home: File = Files.createTempDirectory("ortix-st-$name").toFile()
        var dir = File(home, "Note").apply { mkdirs() }
        val index = MemoryIndex()
        val engine = Engine(index).also { it.folder = DiskFolder(dir) }
        lateinit var process: Process
        lateinit var id: String

        fun start() {
            val conf = File(home, "conf").path
            ProcessBuilder("syncthing", "generate", "--home=$conf", "--no-port-probing").redirectErrorStream(true).redirectOutput(File(home, "gen.log")).start().waitFor()
            File(conf, "config.xml").apply {
                var x = readText()
                x = Regex("<folder .*?</folder>", RegexOption.DOT_MATCHES_ALL).replace(x, "")
                x = x.replace(Regex("<listenAddress>.*?</listenAddress>"), "<listenAddress>tcp://127.0.0.1:$port</listenAddress>")
                for (o in listOf("globalAnnounceEnabled", "localAnnounceEnabled", "relaysEnabled", "natEnabled", "crashReportingEnabled", "startBrowser"))
                    x = x.replace(Regex("<$o>.*?</$o>"), "<$o>false</$o>")
                x = x.replace(Regex("<urAccepted>.*?</urAccepted>"), "<urAccepted>-1</urAccepted>").replace(Regex("<autoUpgradeIntervalH>.*?</autoUpgradeIntervalH>"), "<autoUpgradeIntervalH>0</autoUpgradeIntervalH>")
                writeText(x)
            }
            process = ProcessBuilder("syncthing", "serve", "--home=$conf", "--no-browser", "--no-restart", "--no-upgrade", "--gui-address=127.0.0.1:$gui", "--gui-apikey=prova")
                .redirectErrorStream(true).redirectOutput(File(home, "st.log")).start()
            waitFor("avvio $name") { rest("GET", "system/ping") != null }
            id = Regex("\"myID\"\\s*:\\s*\"([^\"]+)").find(rest("GET", "system/status")!!)!!.groupValues[1]
        }

        fun rest(method: String, path: String, body: String? = null): String? = runCatching {
            val c = URI("http://127.0.0.1:$gui/rest/$path").toURL().openConnection() as HttpURLConnection
            c.requestMethod = method; c.setRequestProperty("X-API-Key", "prova"); c.connectTimeout = 1000; c.readTimeout = 5000
            if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
            if (c.responseCode >= 300) error("${c.responseCode} ${c.errorStream?.reader()?.readText()}")
            c.inputStream.reader().readText()
        }.getOrNull()

        fun share(folder: String, o: Node) {
            checkNotNull(rest("PUT", "config/folders/$folder", """{"id":"$folder","path":"${dir.path}","type":"sendreceive","devices":[{"deviceID":"$id"},{"deviceID":"${o.id}"}],"fsWatcherEnabled":true,"fsWatcherDelayS":1,"rescanIntervalS":3}"""))
        }
        fun pair(o: Node) {
            checkNotNull(rest("PUT", "config/devices/${o.id}", """{"deviceID":"${o.id}","name":"${o.name}","addresses":["tcp://127.0.0.1:${o.port}"]}"""))
            checkNotNull(rest("PUT", "config/folders/note", """{"id":"note","path":"${dir.path}","type":"sendreceive","devices":[{"deviceID":"$id"},{"deviceID":"${o.id}"}],"fsWatcherEnabled":true,"fsWatcherDelayS":1,"rescanIntervalS":3}"""))
        }
        fun online(on: Boolean, o: Node) { rest("POST", "system/${if (on) "resume" else "pause"}?device=${o.id}") }
        fun files() = dir.walkTopDown().filter { it.isFile && !it.path.contains("/.") }.associate { it.relativeTo(dir).path to it.readText() }.toSortedMap()
        fun id(path: String) = index.all().first { it.path == path }.id
        fun text(path: String) = MdDoc.parse(index.all().first { it.path == path }.text).text
        fun set(path: String, text: String) { engine.edit(id(path), Edit(text = text)); engine.push(id(path)) }
    }

    private fun waitFor(what: String, seconds: Int = 60, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!ok()) { check(System.currentTimeMillis() < end) { "Tempo scaduto: $what" }; Thread.sleep(250) }
    }


    @Test fun `due dispositivi spostano la stessa cartella senza doppioni`() {
        assumeTrue(System.getenv("ORTIX_SYNCTHING") == "1")
        val a = Node("telefono", 28584, 28200)
        val b = Node("tablet", 28585, 28201)
        try {
            a.start(); b.start(); a.pair(b); b.pair(a)
            for (t in listOf("Spesa", "Idee", "Viaggio")) a.engine.push(a.engine.create(Edit(title = t, text = "testo di $t"), false))
            waitFor("prima copia") { a.engine.scan(); b.engine.scan(); a.files() == b.files() && b.files().size == 3 }
            val old = listOf(a, b).map { it.dir }
            val before = md(a.dir)
            // In tutte e due le nuove cartelle c'è già una «Spesa» diversa, la stessa.
            val choice = mapOf("Spesa.md" to Trasloco.Scelta.ENTRAMBE)
            for (n in listOf(a, b)) {
                val new = File(n.home, "Nuova").apply { mkdirs() }
                File(new, "Spesa.md").writeText("era già qui")
                sposta(n.dir, new, choice)
                n.dir = new
                n.engine.use(DiskFolder(new), false)
                n.engine.scan()
            }
            a.share("note2", b); b.share("note2", a)
            fun idle(n: Node) = n.rest("GET", "db/completion?folder=note2&device=${(if (n === a) b else a).id}")?.contains(Regex("\"completion\"\\s*:\\s*100")) == true
            waitFor("nuova cartella allineata") { a.engine.scan(); b.engine.scan(); idle(a) && idle(b) && a.files() == b.files() }
            Thread.sleep(4000)
            a.engine.scan(); b.engine.scan()
            val names = a.files().keys
            assertEquals(4, names.size)
            assertEquals(emptyList<String>(), names.filter { "sync-conflict" in it })
            assertEquals(a.files(), b.files())
            for (n in listOf(a, b)) assertEquals(4, n.index.all().size)
            for (dir in old) assertEquals(before, md(dir))
            println("Nuova cartella sui due dispositivi: $names")
        } finally {
            for (n in listOf(a, b)) runCatching { n.process.destroy(); n.process.waitFor(); n.home.deleteRecursively() }
        }
    }
}
