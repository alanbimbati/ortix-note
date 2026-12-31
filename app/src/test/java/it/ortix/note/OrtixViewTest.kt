package it.ortix.note

import com.omgodse.notally.R
import it.ortix.centro.CentroOrtix
import it.ortix.centro.CentroOrtix.Codici
import it.ortix.note.sync.OrtixView
import it.ortix.note.sync.OrtixView.Action
import it.ortix.note.sync.OrtixView.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrtixViewTest {
    private val folder = "/storage/emulated/10/Ortix/Note"
    private fun state(code: String, path: String? = folder, ok: Boolean = true) =
        CentroOrtix.Stato(ok, code, "frase", path, null, 0, 0)

    @Test fun withoutOrtixThereIsNothingToTap() {
        val v = OrtixView.of(false, 0, null, true, folder)
        assertEquals(Kind.MISSING, v.kind)
        assertTrue(v.actions.isEmpty())
    }

    @Test fun silentOrtixIsOpenedAndItsSentenceIsNotShown() {
        val v = OrtixView.of(true, 0, state(Codici.NON_DISPONIBILE, null, false), true, folder)
        assertEquals(Kind.NO_ANSWER, v.kind)
        assertEquals(listOf(Action.OPEN), v.actions)
        assertEquals("", v.explanation)
    }

    @Test fun onlyUpdatedIsCalledSynced() {
        for (code in listOf(Codici.COLLEGATA, Codici.IN_CORSO, Codici.SCONOSCIUTO, "nuovo"))
            assertFalse(OrtixView.title(code) == R.string.ortix_updated)
        assertEquals(R.string.ortix_updated, OrtixView.of(true, 2, state(Codici.AGGIORNATA), true, folder).title)
    }

    @Test fun sameFolderCanBeSharedAndRevokedOnlyWhenShared() {
        val alone = OrtixView.of(true, 1, state(Codici.NON_COLLEGATA), true, "$folder/")
        assertEquals(Kind.SAME, alone.kind)
        assertEquals(listOf(Action.SHARE, Action.OPEN), alone.actions)
        val shared = OrtixView.of(true, 2, state(Codici.COLLEGATA), true, folder)
        assertEquals(listOf(Action.SHARE, Action.REVOKE, Action.OPEN), shared.actions)
    }

    @Test fun anotherFolderNeverShowsTheAssignedState() {
        val v = OrtixView.of(true, 2, state(Codici.AGGIORNATA), true, "/storage/emulated/10/Documents/Note")
        assertEquals(Kind.OTHER, v.kind)
        assertNull(v.title)
        assertEquals(folder, v.otherFolder)
        assertEquals(listOf(Action.MOVE_TO_ASSIGNED, Action.TELL_ORTIX, Action.OPEN), v.actions)
    }

    @Test fun unknownPathIsNotTakenForTheAssignedOne() {
        assertEquals(Kind.OTHER, OrtixView.of(true, 2, state(Codici.AGGIORNATA), true, null).kind)
        assertEquals(Kind.SAME, OrtixView.of(true, 2, state(Codici.AGGIORNATA), true, null, sameUri = true).kind)
    }

    @Test fun withoutFolderOrAssignmentItAsks() {
        assertEquals(Action.USE_ASSIGNED, OrtixView.of(true, 2, state(Codici.NON_COLLEGATA), false, null).actions.first())
        assertEquals(Action.REQUEST, OrtixView.of(true, 2, state(Codici.NON_ASSEGNATA, null), false, null).actions.first())
        val v = OrtixView.of(true, 2, state(Codici.NON_ASSEGNATA, null), true, folder)
        assertEquals(Kind.UNASSIGNED, v.kind)
        assertEquals(R.string.ortix_no_folder, v.title)
    }
}
