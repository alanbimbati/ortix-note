package it.ortix.note

import com.omgodse.notally.R
import it.ortix.note.sync.StState
import it.ortix.note.sync.StView
import it.ortix.note.sync.syncGuide
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** La guida per collegare la cartella: prima Ortix, poi un Syncthing esterno. */
class SyncGuideTest {
    @Test fun senzaOrtixPrimaSiInstallaOrtix() {
        for (external in listOf(false, true)) {
            val guide = syncGuide(StView(), ortix = false, external = external)
            assertEquals(listOf(R.string.st_help_ortix_install, R.string.st_help_ortix_steps, R.string.st_help_external), guide.take(3))
        }
    }

    @Test fun conOrtixSiApreAncheSeCeUnSyncthingEsterno() {
        val guide = syncGuide(StView(), ortix = true, external = true)
        assertEquals(R.string.st_help_ortix_open, guide.first())
        assertEquals(R.string.st_help_above, guide.last())
    }

    @Test fun nienteGuidaSeLaCartellaEGiaNota() {
        assertTrue(syncGuide(StView(marker = true), true, false).isEmpty())
        assertTrue(syncGuide(StView(state = StState.LINKED), true, false).isEmpty())
        assertEquals(listOf(R.string.st_help_off), syncGuide(StView(state = StState.OFF), true, false))
    }

    /** Le voci citate sono quelle scritte nelle schermate di Ortix 0.7.0, in italiano in tutte le lingue. */
    @Test fun iTestiCitanoLeVociDiOrtix() {
        for (dir in listOf("values", "values-it")) {
            val xml = File("src/main/res/$dir/strings.xml").readText()
            fun text(name: String) = xml.substringAfter("<string name=\"$name\">").substringBefore("</string>")
            val steps = text("st_help_ortix_steps")
            for (label in listOf("Sincronizzazione", "Avvia Syncthing in Ortix", "Aggiungi dispositivo", "Cartelle delle app Ortix", "Cambia cartella", "Pronte", "Togli", "Prepara")) {
                assertTrue("$dir: $label", label in steps)
            }
            assertFalse(xml.contains("F-Droid"))
            assertFalse(text("st_help_ortix_install").contains("Syncthing-Fork"))
        }
    }
}
