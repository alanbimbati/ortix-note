package it.ortix.note.sync

import com.omgodse.notally.R
import it.ortix.centro.CentroOrtix
import it.ortix.centro.CentroOrtix.Codici

/** Che cosa dire nella sezione «Sincronizzazione», secondo il contratto di Ortix. Senza Android, per le prove. */
data class OrtixView(
    val kind: Kind,
    val title: Int? = null,
    /** La frase di Ortix, mostrata così com'è. */
    val explanation: String = "",
    val actions: List<Action> = emptyList(),
    /** La cartella che Ortix tiene per Note, quando non è quella in uso. */
    val otherFolder: String? = null,
) {
    enum class Kind { MISSING, NO_ANSWER, NO_FOLDER, SAME, OTHER, UNASSIGNED }
    enum class Action { USE_ASSIGNED, MOVE_TO_ASSIGNED, TELL_ORTIX, REQUEST, SHARE, REVOKE, OPEN }

    val answers get() = kind != Kind.MISSING && kind != Kind.NO_ANSWER

    companion object {
        /**
         * [folderChosen]: Note ha una cartella. [folder]: il suo percorso, se si conosce. [sameUri]: è l'accesso
         * dato da Ortix. [own]: con il contratto 2, lo stato di quella cartella anche quando non è l'assegnata.
         */
        fun of(
            installed: Boolean, contract: Int, stato: CentroOrtix.Stato?, folderChosen: Boolean,
            folder: String?, sameUri: Boolean = false, own: CentroOrtix.Cartella? = null,
        ): OrtixView {
            if (!installed) return OrtixView(Kind.MISSING)
            if (contract == 0 || stato == null || !stato.disponibile) return OrtixView(Kind.NO_ANSWER, actions = listOf(Action.OPEN))
            val assigned = stato.percorso
            if (!folderChosen) return OrtixView(
                Kind.NO_FOLDER, title(stato.codice), stato.spiegazione,
                listOf(if (assigned != null) Action.USE_ASSIGNED else Action.REQUEST, Action.OPEN),
            )
            if (assigned == null) return OrtixView(Kind.UNASSIGNED, title(stato.codice), stato.spiegazione, listOf(Action.REQUEST, Action.OPEN))
            if (sameUri || folder != null && same(folder, assigned)) {
                val shared = stato.codice != Codici.NON_COLLEGATA && stato.codice != Codici.NON_ASSEGNATA
                return OrtixView(Kind.SAME, title(stato.codice), stato.spiegazione, listOfNotNull(Action.SHARE, Action.REVOKE.takeIf { shared }, Action.OPEN))
            }
            return OrtixView(
                Kind.OTHER,
                own?.let { if (!it.condivisa) R.string.ortix_not_shared else title(it.codice) },
                own?.spiegazione.orEmpty(),
                listOfNotNull(Action.MOVE_TO_ASSIGNED, Action.TELL_ORTIX.takeIf { folder != null }, Action.OPEN),
                otherFolder = assigned,
            )
        }

        /** Stessa cartella anche se scritta con maiuscole diverse o con la barra in fondo (memoria di Android). */
        fun same(a: String, b: String) = a.trimEnd('/').equals(b.trimEnd('/'), ignoreCase = true)

        fun title(code: String) = when (code) {
            Codici.NON_ASSEGNATA -> R.string.ortix_no_folder
            Codici.NON_COLLEGATA -> R.string.ortix_not_linked
            Codici.COLLEGATA -> R.string.ortix_waiting
            Codici.IN_CORSO -> R.string.ortix_syncing
            Codici.AGGIORNATA -> R.string.ortix_updated
            Codici.SPENTO -> R.string.ortix_off
            Codici.ATTESA -> R.string.ortix_pending
            Codici.ERRORE -> R.string.ortix_error
            Codici.IGNORATA -> R.string.ortix_ignored
            else -> R.string.ortix_unknown
        }

        fun device(connected: Boolean, updated: Boolean) = when {
            updated -> R.string.ortix_device_updated
            connected -> R.string.ortix_device_connected
            else -> R.string.ortix_device_away
        }
    }
}
