# Soldi

Applicazione Android autonoma per conti, movimenti, ricorrenze, spese e documenti. Interfaccia nativa in inglese. La prima schermata è Overview. Inserimento manuale e consultazione funzionano senza account o rete. Il ramo di lavoro è un candidato in revisione. Non contiene una distribuzione firmata.

```sh
git clone --branch task/soldi-autonoma --recurse-submodules https://github.com/gernalix/Soldi.git
cd Soldi
git submodule update --init --checkout
```

- [Guida in inglese](guide/chapters.md) e [inventario dei contesti](guide/registry.json)
- [Comportamento e limiti](docs/product.md), [privacy](docs/privacy.md), [dati](apps/soldi/docs/dati.md) e [banche](apps/soldi/docs/banche.md)
- [Debug, aggiornamento, export e distribuzione](docs/development.md)
- [Conversione privata di una copia completa](tools/migration/README.md)
- [Provenienza e dipendenze](NOTICE.md)

Il riferimento Git in `shared/android-common` è la sola selezione delle librerie. Compilazione, controlli dei pacchetti, conversione di prova, verifica della guida ed emulatore sono riservati alle tre Actions pubbliche [android-ci](.github/workflows/android-ci.yml), [migration-ci](.github/workflows/migration-ci.yml) e [android-emulator](.github/workflows/android-emulator.yml). Sono ammessi solo dati sintetici e runner GitHub standard.
