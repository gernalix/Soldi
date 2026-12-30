# Sorgenti e verifiche

Apertura in Android Studio con JDK 21, piattaforma 37.1 e build tools 36.0.0. Android minimo 10. Dopo il clone ricorsivo aprire la radice di Soldi. Gradle usa lo script di convenzioni nel submodule. `:apps:soldi` è l'unico prodotto. I moduli comuni restano ispezionabili dai sorgenti con punti di interruzione in `ProfileStore.change`, `BackupEngine.restore` e `SettingsActivity`. La variante di revisione è personalDebug, con suffisso .qa. In questa revisione build, test e installazione di prova si fanno solo sugli emulatori GitHub pubblici. Non installare il pacchetto di revisione come applicazione personale.

## Revisione comune

```sh
git rev-parse HEAD
git rev-parse HEAD:shared/android-common
git -C shared/android-common rev-parse HEAD
```

Gli ultimi due valori devono coincidere. In CI il primo è GITHUB_SHA. Ogni job inizializza il gitlink via HTTPS e ricontrolla URL, modo 160000, stato locale e SHA. Il parametro Gradle `-PcommonRevision="$COMMON_SHA"` viene dal commit del submodule. Settings → Diagnostics mostra App source e Shared source. I due valori sono controllati anche nel codice compilato. La libreria personale entra solo tramite personalImplementation.

Correggere la libreria una volta nel progetto [AndroidCommon](https://github.com/gernalix/AndroidCommon/tree/task/librerie-comuni). Attendere common-ci e common-emulator riusciti sullo stesso SHA intero e raggiungibile. Conservare il riferimento precedente. Su ciascun ramo di lavoro consumatore impostare COMMON_SHA al commit verificato.

```sh
PREVIOUS=$(git rev-parse HEAD:shared/android-common)
git -C shared/android-common fetch origin "$COMMON_SHA"
git -C shared/android-common checkout --detach "$COMMON_SHA"
git add -- shared/android-common
git commit -m "Pin tested common source" -- shared/android-common
```

Per tornare indietro usare PREVIOUS come COMMON_SHA e ripetere su un nuovo commit. Prima del ritorno controllare la compatibilità dello schema con gli archivi già prodotti. Non cancellare i dati dell'app. L'aggiornamento della dipendenza riguarda solo il gitlink. Se cambia il comportamento, aggiornare anche la guida e la dichiarazione di impatto sul ramo prima del push. Ripetere tutte e tre le Actions di Soldi sul candidato risultante.

## Guida e integrazione

Lo standard in `tools/workflowy-guide-sync/README.md` del [submodule comune](../shared/android-common) definisce il registro, il generatore e la procedura privata. La configurazione è in [project.json](../guide/project.json). Le dichiarazioni HelpKey collegano rotte, menu riutilizzabili, dialoghi e pannelli. I selettori e le richieste gestiti da Android hanno l'aiuto nel punto di ingresso. Le istanze di righe e liste senza comportamento indipendente ereditano il contesto della schermata. Non ci sono fogli modali separati. I controlli sui simboli non sostituiscono la revisione del significato di una modifica.

Ogni candidato deve superare il job guide di android-ci. Il registro conserva l’identità pubblica di ogni capitolo e il collegamento al sottonodo. L’app non crea gli indirizzi a partire dagli ID. Il test strumentale risolve tutte le associazioni dell’indice incluso nel pacchetto. Il browser anonimo su GitHub verifica la destinazione effettiva di ogni indirizzo. Per nuovi capitoli dopo la prima pubblicazione seguire la procedura prepare dello standard. Una prenotazione di un capitolo con ID nuovo consente la preparazione in preview e blocca il rilascio finché la destinazione non è verificata. Rivedere impact.json rispetto all'ultimo stato sincronizzato e aggiornare le sole sezioni necessarie. Il canale preview impedisce di considerare la guida come prova di distribuzione. Al passaggio coordinato di versione usare il comando release dello standard, con gli stessi SHA già collaudati. Servono rilettura remota e prova anonima successiva all'ultima scrittura. Conservare la ricevuta sull'host privato. Se manca un controllo, interrompere la consegna e riprendere dal checkpoint. Il ramo e le Actions non pubblicano versioni, non firmano pacchetti e non concedono accessi di scrittura a servizi esterni.

## Export

```sh
python3 -B tools/export.py /percorso/nuovo/Soldi-sources.tar.gz
```

Il file di destinazione deve essere nuovo. Il formato tar.gz ha tempi e ordinamento riproducibili. L'export comprende sorgenti del prodotto, indice offline, template, moduli e licenze delle revisioni registrate. Esclude repository Git, altri prodotti, lettore del vecchio formato, strumenti di pubblicazione e credenziali. Conservare i collegamenti simbolici durante l'estrazione. I file source-revision.txt consentono la diagnostica anche senza .git. La CI genera due archivi, confronta i byte ed esegue entrambe le build su una nuova estrazione senza cache di build.

## Prove

I workflow conservano sette giorni solo XML, rapporti sintetici, analisi di impatto e catture Android. Per ogni prova di conversione completa l’emulatore e il job di parità usano copie sintetiche indipendenti. Il primo usa date relative al giorno della prova e il secondo una data fissa. Il test strumentale legge tutte le tabelle utente nei due profili ripristinati e ne confronta conteggi e impronte con la proiezione della propria simulazione. Dopo la modifica del pagamento ripete il confronto tra il contenuto salvato e il ripristino dal backup automatico. Il rapporto device.json conserva i risultati dei confronti e le impronte delle due fasi. Il bundle Play è senza firma. Nessun APK o AAB è un artefatto da distribuire. I risultati contano soltanto se tutti i job e gli step sono riusciti per la revisione in esame. Le credenziali fittizie di prova sono effimere. Le prove private successive e il passaggio a un servizio bancario reale richiedono un ambiente di distribuzione dedicato.

## Isolated App Links acceptance branch

The temporary `task/soldi-app-links-smoke-20261231` branch adds a review-only HTTPS intent filter for `https://soldi.danielegalati.com/soldi/v1/overview`; the unsigned Play variant is unchanged. The hosted Android runner reports only the ephemeral QA certificate's public SHA-256 fingerprint, waits a bounded time for the matching public Digital Asset Links statement, then uses Android's actual domain verifier and an unqualified VIEW intent to open Overview. It distinguishes a direct fresh-install launch from a launch after ordinary first use, and never modifies link defaults. No forced verification state, distributor signing key, APK artifact or real records are used. Remove the QA public association after the test. This is intentionally a proof of routing to the native product, not an implementation of record-level links or a release candidate.

## Optional image comparison

The on-demand quantized TinyCLIP model and vocabulary come from onnx-community/TinyCLIP-ViT-8M-16-Text-3M-YFCC15M-ONNX at revision `9463a9c508a344c837ffefe9d724f3827bf2dc79`. VisualIndex.kt binds the file digests and contains the MIT notice, copyright Microsoft Corporation. It writes the notice alongside the verified files. No weights are distributed in the app. The runtime dependency is ONNX Runtime for Android 1.32.0 under the MIT license. The separate on-device text reader uses ML Kit. The public emulator stays offline and cancels the optional model prompt. Test ranking, tokenization, digest rejection, synthetic vector persistence and gallery routing separately from live model acquisition.
