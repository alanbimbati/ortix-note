package it.ortix.centro

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * Trasferimento guidato del contenuto di una cartella in un'altra. Kotlin puro, un solo file: si
 * copia nelle app insieme a [CentroOrtix].
 *
 * Regole: l'origine non viene mai modificata; nella destinazione non si sovrascrive e non si
 * cancella niente, tranne i propri temporanei; ogni file è riletto prima di prendere il suo nome.
 * Non c'è un registro: rifare il piano dopo un'interruzione basta, perché ciò che è già arrivato
 * risulta uguale.
 */
object Trasloco {
    /** Syncthing ignora i file che iniziano così: una copia a metà non viaggia. */
    const val TEMPORANEO = ".syncthing.ortix-trasloco-"

    /** Una cartella e tutto ciò che contiene. I percorsi sono relativi e usano `/`. */
    interface Albero {
        /** Tutti i file, anche nascosti, con la dimensione. */
        fun elenco(): Map<String, Long>
        fun leggi(percorso: String): InputStream
        /** Crea un file nuovo, con le cartelle che mancano. Fallisce se il nome c'è già. */
        fun crea(percorso: String): OutputStream
        /** Dà un nome nuovo nella stessa cartella. Fallisce se il nome c'è già. */
        fun rinomina(percorso: String, nome: String)
        /** Solo per i temporanei di questo trasferimento. */
        fun elimina(percorso: String)
    }

    enum class Scelta {
        /** La versione di origine arriva accanto, con un altro nome. */
        ENTRAMBE,
        /** Nella destinazione resta la sua; quella di origine rimane solo nell'origine. */
        DESTINAZIONE
    }

    class Piano(
        /** File che nella destinazione non ci sono. */
        @JvmField val nuovi: List<String>,
        /** Già uguali: non si toccano. */
        @JvmField val uguali: List<String>,
        /** Stesso nome, contenuto diverso: decide l'utente. */
        @JvmField val diversi: List<String>,
        /** Ciò che la destinazione contiene già e l'origine no. */
        @JvmField val soloLa: Int,
        @JvmField val byte: Long
    ) {
        val totale: Int get() = nuovi.size + uguali.size + diversi.size
    }

    /** Lo spazio che serve, con un margine: basta per i nuovi e per le seconde copie. */
    fun spazioSufficiente(piano: Piano, liberi: Long?): Boolean = liberi == null || liberi >= piano.byte + MARGINE

    private const val MARGINE = 20L * 1024 * 1024

    /** File di Syncthing e temporanei: ognuno ha i suoi, non si trasferiscono. */
    fun interno(percorso: String): Boolean {
        val parts = percorso.split('/')
        val name = parts.last()
        return parts.any { it == ".stfolder" || it == ".stversions" } || name == ".stignore" ||
            name.startsWith(".syncthing.") || name.startsWith("~syncthing~")
    }

    /** Due percorsi veri della stessa cartella, o una dentro l'altra. */
    fun sovrapposte(origine: String?, destinazione: String?): Boolean {
        if (origine == null || destinazione == null) return false
        // La memoria condivisa di Android non distingue le maiuscole.
        val a = origine.trimEnd('/').lowercase() + "/"
        val b = destinazione.trimEnd('/').lowercase() + "/"
        return a.startsWith(b) || b.startsWith(a)
    }

    /**
     * Quando i percorsi non si conoscono: un segno lasciato in una cartella si vede dall'altra?
     * Il segno viene tolto subito.
     */
    @Throws(IOException::class)
    fun stessaCartella(origine: Albero, destinazione: Albero): Boolean =
        visibile(destinazione, origine) || visibile(origine, destinazione)

    private fun visibile(dove: Albero, da: Albero): Boolean {
        val segno = TEMPORANEO + "sonda-" + UUID.randomUUID()
        dove.crea(segno).close()
        return try {
            da.elenco().keys.any { it.substringAfterLast('/') == segno }
        } finally {
            dove.elimina(segno)
        }
    }

    /** Non scrive niente. */
    @Throws(IOException::class)
    fun piano(origine: Albero, destinazione: Albero): Piano {
        val there = destinazione.elenco().filterKeys { !interno(it) }
        val names = there.keys.associateBy { it.lowercase() }
        val nuovi = ArrayList<String>()
        val uguali = ArrayList<String>()
        val diversi = ArrayList<String>()
        var byte = 0L
        val here = origine.elenco().filterKeys { !interno(it) }
        val mine = here.keys.mapTo(HashSet()) { it.lowercase() }
        for ((path, size) in here.entries.sortedBy { it.key }) {
            val other = names[path.lowercase()]
            when {
                other == null -> nuovi += path
                there.getValue(other) == size && impronta(origine, path) == impronta(destinazione, other) ->
                    uguali += path
                else -> {
                    // Dopo un'interruzione la seconda copia può esserci già: allora è arrivato.
                    val print = impronta(origine, path)
                    val second = names[secondoNome(path, print).lowercase()]
                    if (second != null && there.getValue(second) == size && impronta(destinazione, second) == print) {
                        uguali += path
                        mine += second.lowercase()
                    } else {
                        diversi += path
                    }
                }
            }
            if (other == null || path in diversi) byte += size
        }
        return Piano(nuovi, uguali, diversi, there.keys.count { it.lowercase() !in mine }, byte)
    }

    /**
     * Copia i nuovi e, per i diversi, ciò che dice [scelte]. Un diverso senza scelta ferma tutto
     * prima di scrivere. [fermati] si controlla tra un file e l'altro.
     */
    @Throws(IOException::class)
    fun copia(
        origine: Albero,
        destinazione: Albero,
        piano: Piano,
        scelte: Map<String, Scelta>,
        fermati: () -> Boolean = { false },
        avanzamento: (fatti: Int, da: Int) -> Unit = { _, _ -> }
    ): Int {
        val missing = piano.diversi.filter { it !in scelte }
        if (missing.isNotEmpty()) throw IOException("Manca la scelta per «${missing.first()}»")
        pulisci(destinazione)
        val work = piano.nuovi + piano.diversi.filter { scelte[it] == Scelta.ENTRAMBE }
        var copied = 0
        // Elencare una cartella grande costa: lo si fa una volta e si tiene il conto.
        val names = destinazione.elenco().keys.associateByTo(HashMap()) { it.lowercase() }
        work.forEachIndexed { index, path ->
            if (fermati()) return copied
            if (porta(origine, destinazione, names, path, path in piano.diversi)) copied++
            avanzamento(index + 1, work.size)
        }
        return copied
    }

    /**
     * Ciò che ancora non è arrivato come deciso, rileggendo tutto. Vuoto vuol dire che si può
     * cambiare cartella: anche un file scritto nell'origine durante la copia compare qui.
     */
    @Throws(IOException::class)
    fun mancanti(origine: Albero, destinazione: Albero, scelte: Map<String, Scelta>): List<String> {
        val piano = piano(origine, destinazione)
        val there = destinazione.elenco()
        val names = there.keys.associateBy { it.lowercase() }
        return piano.nuovi + piano.diversi.filter { path ->
            when (scelte[path]) {
                Scelta.DESTINAZIONE -> false
                Scelta.ENTRAMBE -> {
                    val print = impronta(origine, path)
                    val other = names[secondoNome(path, print).lowercase()]
                    other == null || impronta(destinazione, other) != print
                }
                null -> true
            }
        }
    }

    /** Il nome della seconda copia dipende solo dal contenuto: due telefoni ottengono lo stesso file. */
    fun secondoNome(percorso: String, impronta: String): String {
        val slash = percorso.lastIndexOf('/')
        val name = percorso.substring(slash + 1)
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        return percorso.substring(0, slash + 1) + name.substring(0, dot) +
            " (copia ${impronta.take(8)})" + name.substring(dot)
    }

    private fun porta(
        origine: Albero, destinazione: Albero, names: MutableMap<String, String>, path: String, secondo: Boolean
    ): Boolean {
        val print = impronta(origine, path)
        val target = if (secondo) secondoNome(path, print) else path
        names[target.lowercase()]?.let {
            if (impronta(destinazione, it) == print) return false
            throw IOException("«$target» è cambiato nella destinazione: rifai l'anteprima")
        }
        val temporary = target.substring(0, target.lastIndexOf('/') + 1) + TEMPORANEO + UUID.randomUUID() + ".tmp"
        var done = false
        try {
            origine.leggi(path).use { input -> destinazione.crea(temporary).use { input.copyTo(it) } }
            if (impronta(destinazione, temporary) != print) throw IOException("La copia di «$path» non corrisponde")
            destinazione.rinomina(temporary, target.substringAfterLast('/'))
            done = true
            names[target.lowercase()] = target
        } finally {
            if (!done) runCatching { destinazione.elimina(temporary) }
        }
        return true
    }

    /** Residui di un trasferimento interrotto. */
    private fun pulisci(destinazione: Albero) {
        destinazione.elenco().keys.filter { it.substringAfterLast('/').startsWith(TEMPORANEO) }
            .forEach { destinazione.elimina(it) }
    }

    fun impronta(albero: Albero, percorso: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        albero.leggi(percorso).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
