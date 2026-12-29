# Ortix Note

Note veloci e liste della spesa per Android, tutte sul telefono. Ogni nota è un file Markdown leggibile, in una cartella che scegli tu:
puoi sincronizzarla con [Syncthing](https://syncthing.net) e tenerla dentro un vault di Obsidian. Niente account, cloud o Google Play Services.

**Ortix Note è un fork modificato e non ufficiale di Notally. Deriva da [Notally](https://github.com/OmGodse/Notally) 6.2 di OmGodse e [collaboratori](CONTRIBUTORS.md).**
Grazie a loro: l'interfaccia e gran parte del codice sono i loro. Questa è una versione modificata e indipendente: per i suoi difetti non rivolgerti a loro.

## Che cosa fa

- Una nota, un file `.md`. Liste con `- [ ]` e `- [x]`; etichette, colore, fissata e date nel frontmatter.
- Campi e Markdown che non conosce restano identici. Un file che non modifichi non viene riscritto.
- Se la cartella contiene già dei file, resta in sola lettura finché non modifichi una nota.
- Rileva le modifiche esterne e unisce le copie `.sync-conflict`. Se due versioni si contraddicono, le tiene entrambe e chiede.
- Cestino, archivio, ricerca, esportazione in PDF, TXT, MD e HTML.
- Widget con una nota o una lista da spuntare, widget e tasto rapido per una nuova nota.
- Dettatura solo se il telefono riconosce la voce senza rete.
- Stato di Syncthing: riconosce la cartella; con la chiave, facoltativa, dice se è arrivata agli altri dispositivi.
- Italiano e inglese, tema chiaro e scuro, Android 8 o successivo.

## Permessi

- `INTERNET`: solo per parlare con Syncthing su questo stesso telefono (`127.0.0.1`), e solo se inserisci la chiave.
- `RECORD_AUDIO`: solo per la dettatura, chiesto al primo uso.

## Compilare

Servono JDK 17 e Android SDK 36: `./gradlew assembleDebug`. Test: `./gradlew testDebugUnitTest`; con `ORTIX_SYNCTHING=1` si aggiunge la prova con due Syncthing veri.
Scelte e limiti sono in docs/progetto.md.

## Licenza

[GNU GPL 3.0](LICENSE.md), come Notally. Le modifiche sono di dicembre 2026 e si vedono nella cronologia di git dopo il commit `fed020a`.

## In English

Quick notes and shopping lists for Android, stored as readable Markdown files in a folder you choose. Works with Syncthing and inside an Obsidian vault.
Modified version of [Notally](https://github.com/OmGodse/Notally) by OmGodse and contributors, under the GNU GPL 3.0.

---

## English

Ortix Note is a **modified, unofficial fork of [Notally](https://github.com/OmGodse/Notally) 6.2** by OmGodse and contributors (GPL-3.0). Quick notes and shopping lists kept as Markdown files in a folder you choose, with optional Syncthing status. No account, no cloud. Tested on an emulator only. Do not report its problems to the Notally authors.
