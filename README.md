# ICON-CH1 Sentinel

Strumento Android sperimentale per parapendio e cross-country (XC) che combina un **overlay flottante** sempre accessibile e una **mappa interattiva del vento** basata su dati **Open-Meteo (`icon_seamless`)** e **OSMDroid**.

> Nota operativa: è un ausilio di consultazione rapida (*sounding-lite* a griglia), non sostituisce stazioni meteo reali, webcam, radiosondaggi o valutazione diretta delle condizioni di volo.

## Funzionalità principali

* **Overlay flottante (`OverlayService`)**
  * Foreground service con tracking GPS a soglia e aggiornamento orario.
  * Formattazione monospazio compatta, una quota per riga, senza a capo automatici.
  * Carosello temporale (`-1h`, `ORA`, `+1h`, `+2h`) con intervallo configurabile (6 s).
  * Trascinabile liberamente; il tap apre la mappa a schermo intero e viene soppresso automaticamente durante la visualizzazione della mappa.
* **Analisi verticale e termodinamica (`IconCh1Client`)**
  * Livelli barometrici `925`, `850`, `700`, `600 hPa` con altezze geopotenziali, vento, direzione a 16 settori e temperature, affiancati al dato a `10m` / `2m`.
  * Gradiente termico verticale ($\Gamma$) e classificazione per strati (`INV`, `STB`, `COND`, `INST`).
  * Stima base cumulo / LCL con flag di saturazione/nebbia (`NEBBIA`) e integrazione di `CAPE` e `CIN` (ove esposti dal modello).
  * Euristica di allerta favonio (`OK`, `WARN`, `FOEHN`) con colorazione dedicata dell'overlay.
* **Mappa vento interattiva (`WindMapActivity`)**
  * Fondale cartografico OSMDroid (`XYTileSource` configurato con user-agent e cache locale) e velo scuro per la leggibilità.
  * Griglia multi-punto (`fetchWindGrid`) con heatmap interpolata (scala verde chiaro → giallo → rosso → viola in stile XCTherm) e vettori orientati secondo il flusso.
  * Controlli: 1 dito per pan/zoom sulla mappa, 2 dita per scorrere orario (`←/→`) e quota (`↑/↓`), pulsante `X` per chiudere.

## Struttura del progetto

* `app/src/main/java/com/example/iconch1sentinel/IconCh1Client.kt` — Client API, parsing profili/griglia, calcolo stabilità e rampa cromatica.
* `app/src/main/java/com/example/iconch1sentinel/OverlayService.kt` — Servizio in primo piano, GPS, carosello e gestione `WindowManager`.
* `app/src/main/java/com/example/iconch1sentinel/WindMapActivity.kt` — `MapView` OSMDroid, proiezione geografica e `WindFieldView`.
* `app/src/main/AndroidManifest.xml` — Permessi, activity e dichiarazione del foreground service (`specialUse|location`).
* `app/build.gradle.kts` — Configurazione Gradle Kotlin DSL (SDK 26–34, JVM 17, `preference-ktx`, `osmdroid`).

## Requisiti e permessi

* Android `minSdk 26` (consigliato `compileSdk 34`, JDK 17).
* Permessi richiesti: `INTERNET`, `SYSTEM_ALERT_WINDOW` (overlay su altre app), `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`, `FOREGROUND_SERVICE` (`specialUse` e `location`).

## Build e test

1. Apri il progetto in Android Studio e sincronizza Gradle.
2. Verifica che il tile provider in `WindMapActivity.kt` rispetti i termini d'uso e la cache su disco.
3. Installa l'APK, concedi i permessi di posizione e sovrapposizione, avvia l'overlay e tocca il box per testare griglia e gesture.

## Limiti noti e roadmap

* Il rendering della heatmap proiettata gira sul thread UI: su dispositivi datati può convenire ridurre la risoluzione del bitmap o ricalcolarlo solo a fine pan/zoom.
* La copertura `convective_inhibition` su `icon_seamless` può variare o restituire `n/d` a seconda di area e orario.
* Prossimi passi possibili: toggle manuale del carosello, soglie di vento in quota separate dal favonio, tile orografici/offline dedicati.
