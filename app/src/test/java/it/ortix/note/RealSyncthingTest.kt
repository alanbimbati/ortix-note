// Impalcatura da Ortix Calendario.
package it.ortix.note

import it.ortix.note.core.*
import it.ortix.note.sync.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files

/**
 * Due dispositivi con due istanze vere di Syncthing, isolate: configurazione temporanea, solo 127.0.0.1, nessun annuncio.
 * Si attiva con `ORTIX_SYNCTHING=1 ./gradlew testDebugUnitTest --tests '*RealSyncthing*'`.
 */
class RealSyncthingTest {
    private inner class Node(val name: String, val gui: Int, val port: Int) {
        val home: File = Files.createTempDirectory("ortix-st-$name").toFile()
        val dir = File(home, "Note").apply { mkdirs() }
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

    private fun waitFor(what: String, seconds: Int = 40, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!ok()) { check(System.currentTimeMillis() < end) { "Tempo scaduto: $what" }; Thread.sleep(250) }
    }

    @Test fun `due dispositivi con Syncthing vero`() {
        assumeTrue(System.getenv("ORTIX_SYNCTHING") == "1")
        val a = Node("telefono", 28484, 28100)
        val b = Node("tablet", 28485, 28101)
        val copies = HashSet<String>()
        try {
            a.start(); b.start(); a.pair(b); b.pair(a)
            for ((t, x) in listOf("Diversa" to "uno\ndue\ntre\nquattro\ncinque", "Contesa" to "uno\ndue\ntre")) a.engine.push(a.engine.create(Edit(title = t, text = x), false))
            fun same() = run {
                copies += (a.files().keys + b.files().keys).filter { "sync-conflict" in it }
                a.engine.scan(); b.engine.scan()
                a.files() == b.files()
            }
            waitFor("prima copia") { same() && b.files().size == 2 }

            // Senza rete: tutti e due modificano.
            a.online(false, b); b.online(false, a)
            a.set("Diversa.md", "da A\nuno\ndue\ntre\nquattro\ncinque"); a.set("Contesa.md", "uno\nda A\ntre")
            Thread.sleep(1100)
            b.set("Diversa.md", "uno\ndue\ntre\nquattro\ncinque\nda B"); b.set("Contesa.md", "uno\nda B\ntre")
            Thread.sleep(3500)
            a.online(true, b); b.online(true, a)
            waitFor("unione") { same() && listOf(a, b).all { it.text("Diversa.md") == "da A\nuno\ndue\ntre\nquattro\ncinque\nda B" && it.index.get(it.id("Contesa.md"))!!.copies.size == 1 } }

            assertTrue("Syncthing doveva creare almeno due copie: $copies", copies.size >= 2)
            val copy = a.index.get(a.id("Contesa.md"))!!.copies.single()
            assertEquals(setOf("uno\nda A\ntre", "uno\nda B\ntre"), a.engine.versions(a.id("Contesa.md"), copy)!!.toList().map { MdDoc.parse(it).text }.toSet())
            a.engine.resolve(a.id("Contesa.md"), copy, Choice.BOTH_IN_ONE)
            waitFor("scelta arrivata") { same() && a.files().keys == setOf("Contesa.md", "Diversa.md") && b.index.get(b.id("Contesa.md"))!!.copies.isEmpty() }
            assertTrue(b.text("Contesa.md").lines().containsAll(listOf("da A", "da B")))

            // Lo stato letto dall'app, con la chiave.
            val link = StClient.link(a.gui, "prova")
            val f = File(a.dir, "Diversa.md")
            fun state() = Syncthing.check(Signals(), a.dir.path, listOf(Recent("Diversa.md", f.length(), f.lastModified()) { f.readBytes() }), link)
            waitFor("aggiornata") { state().let { it.state == StState.UPDATED && it.devices == listOf("tablet") && it.warning != null } }
            f.appendText("\nancora")
            assertNotEquals(StState.UPDATED, state().state)
        } finally {
            for (n in listOf(a, b)) runCatching { n.process.destroy(); n.process.waitFor(); n.home.deleteRecursively() }
        }
    }
}
