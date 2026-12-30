# Conversione privata offline

Eseguire questa procedura **solo dopo la revisione**, sul proprio computer privato e su un volume cifrato, senza collegamento alle banche. Non caricare archivi, chiavi o rapporti privati in Cloud, Git, chat o Actions. Non usare dati veri nel pacchetto QA. Il comando produce un backup per `com.gernalix.soldi`. Il percorso di prova riservato ai runner usa l'identità distinta con suffisso .qa.

## Prima della copia

1. Conservare l'app di provenienza installata, i suoi archivi originali, le chiavi e una copia recuperabile indipendente. Non modificare la sorgente durante il passaggio. Sospendere registrazioni, importazioni automatiche e letture bancarie. Attendere la conclusione delle scritture e dell'eventuale sincronizzazione del provider.
2. Creare un nuovo backup completo coerente di tutti i profili, anche inattivi, con il normale export completo. Controllare nomi, profilo attivo, revisione, ora di creazione e presenza dei documenti. Preferire il pacchetto ZIP v1 o lo stesso pacchetto protetto con age. Una singola copia del file .db da un'app aperta potrebbe perdere le scritture confermate nel WAL.
3. Copiare l'intero pacchetto sul volume privato e renderlo di sola lettura. Non decrittare a mano nella directory dei sorgenti. Mantenere spazio disponibile per almeno sei volte la dimensione non compressa più margine. Verificare che il prodotto di destinazione non contenga ancora dati. Se ha già dati, fermarsi e proteggerli separatamente. Non cancellarli per forzare l'import.
4. Usare il checkout della revisione approvata con il suo submodule inizializzato, Python 3.11 o successivo, SQLite con supporto WAL, age e age-keygen con supporto ibrido. La prova pubblica usa age 1.3.2. Usare una sola identità ibrida per la destinazione. Custodire la chiave segreta separatamente dai backup. Una chiave di origine, se necessaria, è indipendente.

## Comandi

Dalla radice del checkout, adattare solo i percorsi. La cartella privata deve essere esterna al checkout e non sincronizzata pubblicamente. Usa permessi 600 per le chiavi. Se hai già l'identità ibrida, **salta** la creazione. Non sostituire mai una chiave esistente.

```sh
umask 077
PRIVATE=/volume-cifrato/trasferimento
SOURCE="$PRIVATE/ultima-copia.zip.age"
KEY=/volume-chiavi/soldi.key
INPUT_KEY=/volume-chiavi/lettura.key
age-keygen -pq -o "$KEY"
age-keygen -y "$KEY" > "$PRIVATE/destinatario.pub"
```

Per una sorgente ZIP non cifrata omettere entrambi gli argomenti `--source-key "$INPUT_KEY"` e indicare il file ZIP in SOURCE. Non digitare il segreto sulla riga di comando.

```sh
python3 -B tools/migration/convert.py --source "$SOURCE" --source-key "$INPUT_KEY" \
  --identity "$KEY" --out "$PRIVATE/verifica-01" --dry-run \
  --issues "$PRIVATE/problemi-verifica-01.json"
```

La simulazione esegue anche il ritorno dal backup cifrato in un'area privata temporanea. Mantiene solo il rapporto con un indicatore READY di simulazione. Esaminare separatamente ogni profilo in parity.json. Se mancano file, se c'è un riferimento ambiguo o se i conti non quadrano, fermarsi. Non sostituire una foto con il suo indirizzo o una miniatura.

```sh
python3 -B tools/migration/convert.py --source "$SOURCE" --source-key "$INPUT_KEY" \
  --identity "$KEY" --out "$PRIVATE/conversione-01" \
  --verified-dry-run "$PRIVATE/verifica-01/parity.json" \
  --issues "$PRIVATE/problemi-conversione-01.json"
```

Verificare codice di uscita zero, READY di backup cifrato, result verified, matchedDryRun true e unresolved vuoto. Il controllo arresta la conversione prima di READY se la revisione, il prodotto, i profili, le trasformazioni, le esclusioni o i dati verificati differiscono dalla simulazione. Confrontare sourceRevisionSha256 con la simulazione e confrontare il digest del file con backupSha256. Se la copia o le scritture sono cambiate, ripetere da una nuova copia in cartelle nuove. Un nuovo cifrato ha casualità e istante propri. A identità e contenuto uguali, le relazioni e i record rimangono stabili.

## Confronti e trasformazioni

* `layout.json` registra identità, versione 30 e nomi e tipi ammessi per le 18 tabelle finanziarie. Il lettore riconosce l'involucro dal digest del formato, convalida i profili e controlla dimensioni e SHA-256 di ciascun membro. Le copie di directory sigillate richiedono anche `wal` nel manifest con un booleano esplicito per ogni profilo ed eventuali `profiles/ID.db-wal` coperti dal medesimo inventario. Non costruire una directory da file acquisiti in momenti diversi. I frame devono terminare con una conferma valida. Solo i file di staging possono ricevere indici SQLite temporanei.
* Il lettore usa database separati in sola lettura e transazioni coerenti. La destinazione parte dai contratti SQL del prodotto e della revisione fissata. Sono verificati integrità SQLite, chiavi esterne, righe e relazioni. ID locali stabili sostituiscono le chiavi esterne al prodotto. Per controparti e punti vendita resta solo il testo finanziario necessario. Le rubriche rimangono escluse.
* `sourceCounts` elenca le righe originali. `sourceProjection`, `destination` e `restored` confrontano proiezione ammessa, nuova base e lettura dopo decifratura. Confrontano impronte delle righe, saldi decimali per conto e valuta, date, transazioni, gambe, carte, scadenze, tag, ricevute, storico bancario e documenti. Non sommare assieme valute diverse. Le verifiche semantiche personali rimangono indispensabili.
* Nei database di provenienza gli istanti finanziari sono interi Unix UTC in millisecondi, come createdAtMs nel manifest. Per dati bancari, ricevute e abbonamenti gli istanti ISO richiedono Z o uno scarto esplicito. La precisione oltre il millisecondo viene troncata. Le date civili e le regole restano distinte. Gli istanti operativi nuovi sono interi a 64 bit UTC. I documenti storici mantengono la loro rappresentazione originale quando ammessa.
* `sourceGeneration` e `backupCreatedAtMs` descrivono la copia. `latestBankReadingMs` descrive la lettura valida per conto e può essere precedente. Il convertitore non aggiorna i conti online. La cache completa, le associazioni e gli archivi `soldi.banking.raw.v1.*` vengono controllati prima della proiezione. Se un originale contiene campi non ammessi, resta nella copia privata e il nuovo documento contiene solo i dati ammessi. Il rapporto distingue conservazione integrale ed esclusioni. Con materiale ambiguo la conversione si interrompe.
* Per ogni carta riconoscibile nei documenti si riusa la sola corrispondenza tra banca e ultime quattro cifre. Se manca, si registra una sola carta osservata senza numero, conto, stato o scadenza. La voce `maskedCardFromStatement` distingue le aggiunte. Un conflitto di identità blocca il passaggio. Nessuna osservazione imposta una carta predefinita per importare pagamenti.
* Le immagini di transazioni e righe PHOTO_ITEM sono ricostruite dai BLOB, controllate per byte, ordine e impronta e riscritte a blocchi da 128 KiB. Gli URI originari sono esclusi. Sono portabili opzioni di visualizzazione, alias, dati finanziari delle ricevute e previsioni riconosciute. Consensi, credenziali, sincronizzazione, stato esterno, file non finanziari e archivi generici di altri domini restano fuori. Non viene clonata la cronologia generale di altri domini. Il nuovo profilo registra l'importazione.
* `transformations`, `exclusions` e i conteggi sono privati, anche quando mancano etichette personali. Il file --issues è scritto esclusivamente in caso di blocco e non sostituisce un file esistente.

## Ripristino e ritorno

Trasferire privatamente il solo Soldi.bundle.age verificato. Nell'app definitiva ancora inutilizzata aprire **Settings → Database & backup → Restore all profiles**, scegliere il file e inserire la corrispondente chiave segreta age solo per il ripristino. Non usare Import history o un import SQLite. Il contrassegno initialImport impedisce di sostituire un archivio già in uso.

Confrontare profilo attivo e inattivi, ultimi movimenti, saldi, carte, scadenze, associazioni, fotografie e storia bancaria con il rapporto. Controllare la leggibilità degli originali sul dispositivo. Riconfigurare separatamente cartella SAF, destinatario pubblico, promemoria ed eventuali consensi. Verificare un primo backup cifrato automatico. Solo allora riprendere le scritture sulla destinazione scelta.

Un'interruzione o un errore di spazio richiede una directory di destinazione nuova. Non usare file parziali o privi di READY. Dopo un arresto forzato proteggere anche eventuali directory temporanee .soldi-private-* sul volume cifrato. Lasciare intatti gli originali. Se dopo il ripristino qualcosa non coincide, sospendere le scritture, mettere al sicuro i nuovi dati e usare **Profiles → Undo last replacement** prima di una nuova sostituzione. Riprendere dall'originale recuperabile quando necessario. Non disinstallare l'app precedente.
