# Soldi

## Dati di competenza

Conti, carte, transazioni, trasferimenti, rate, ricorrenze, prodotti e negozi hanno identità interne. Gli importi conservano precisione, segno e valuta.

## Letture bancarie

[Home banking](banche.md) include l’opzione **Automatic pull**. La copia normalizzata risiede nelle tabelle `bank_reading`, `bank_account`, `bank_balance` e `bank_movement`. Credenziali e consenso rimangono sul dispositivo.

## Contratto della conversione

Il [convertitore separato](../../../tools/migration/README.md) proietta le fonti ammesse in database nuovi per profilo. Le convenzioni comuni sono nel submodule. La verifica sui dati personali resta da eseguire privatamente.

`finance_accounts`, `finance_line_items`, `finance_cards`, `finance_products`, `finance_titles`, `finance_chains`, `finance_stores`, `finance_transactions`, `finance_tags`, `finance_transaction_tags`, `finance_transfers`, `finance_macros`, `finance_recurrences`, `finance_recurrence_tags`, `finance_recurrence_overrides`, `finance_attachments`, `finance_photo_index`, `finance_owned_items`, `soldi.banking.v1`, `soldi.banking.raw.v1.%`.

## Isolamento

Le controparti possono avere un nome locale. Eliminare rimandi esterni anche dalle ricorrenze. Conservare per contenuto gli allegati del pagamento e quelli dei singoli articoli. Una foto dello scontrino resta facoltativa e indipendente dall’OCR. Il totale addebitato si contabilizza una volta. Le righe di dettaglio non producono movimenti aggiuntivi. Credenziali e autorizzazioni bancarie richiedono una configurazione separata sul dispositivo.

## Campi ripetuti nel profilo attivo

L’indice dei facet si ricava in memoria da una lettura coerente del profilo Soldi. Comprende le transazioni non eliminate, le singole righe degli acquisti e i movimenti bancari salvati, su tutte le date. Non aggiunge colonne, dati ai backup o chiamate di rete. Tornare alla lista dopo una modifica ricalcola i risultati. Il cambio di profilo chiude la navigazione e scarta la cache dei documenti dell’altro profilo.

Un link richiede due occorrenze distinte nello stesso campo. Usare l’identità locale quando esiste e mantenere separati i tipi di campo. Per il testo si uniformano spazi, maiuscole e rappresentazione Unicode. Per le quantità si confrontano decimali esatti. Le date dei pagamenti usano il fuso corrente. Le settimane seguono l’anno ISO. Ore e minuti restano distinti e gli intervalli si calcolano in secondi fra pagamenti consecutivi, escludendo durate nulle. Non dedurre l’ora di un acquisto dalla data di contabilizzazione o dal salvataggio del documento bancario. Il pagamento e il movimento riconciliato valgono una sola occorrenza. Ogni riga prodotto vale una, a prescindere dalla quantità. Le tre sezioni della vista possono mostrare lo stesso acquisto e hanno contatori indipendenti. Non sommarli per ottenere il numero di spese.

Per un estratto contano il conto di origine e il riferimento del movimento. Le versioni archiviate non moltiplicano le occorrenze. I campi supplementari provengono soltanto da stringhe descrittive ammesse nella posizione documentata del movimento. Il percorso del campo fa parte della chiave. Non usare importi, saldi, prezzi, identificativi esterni, credenziali, numeri completi di carta o testo OCR come dimensioni di ricerca. Se un originale non si può leggere, indicare la copertura parziale e mantenere accessibile il resto del profilo.

## Prova di accettazione con dati sintetici

Provare entrate, uscite e un trasferimento con due conti, una ricorrenza e una ricevuta con due foto. Scegliere una ricevuta con righe la cui somma differisce dal totale confermato. Confrontare saldi per valuta, totale effettivo, rapporto fra i due movimenti e impronte degli allegati. Provare anche ad aggiungere una foto a una spesa esistente e verificare che il saldo rimanga invariato.
