# Architektur

## Ziele

- Aufnahmen gelangen nur vom Rekorder aufs Handy. Keine Cloud für Audio, Transkripte oder Stimmabdrücke.
- Transkription (Deutsch) und Sprechererkennung laufen lokal auf iPhone 14 und vergleichbaren Android-Geräten.
- Möglichst viel Logik ist einmal geschrieben und unter Linux testbar, damit KI-Agenten sie zuverlässig ändern können.

## Schichten

```
┌──────────────── iosApp (SwiftUI) ─────────────┐   ┌──────────── androidApp (Compose) ────────────┐
│ CoreBluetooth-Link, NEHotspotConfiguration,   │   │ Android-BLE-Link, WifiNetworkSpecifier,       │
│ Keychain, BGContinuedProcessingTask,          │   │ Keystore, Foreground-Service,                 │
│ sherpa-onnx (Swift-API)                       │   │ sherpa-onnx (Kotlin-API)                      │
└───────────────────────┬───────────────────────┘   └──────────────────────┬────────────────────────┘
                        │        PlaudLink · RsaPkcs1Decryptor · RecordingSink               │
┌───────────────────────┴─────────────── shared (Kotlin Multiplatform) ────┴────────────────────────┐
│ plaud/   Advertisement, Pakete, Antworten, Sitzungsverschlüsselung, PlaudClient (Ablauf)            │
│ crypto/  ChaCha20, Poly1305, ChaCha20-Poly1305, PEM                                                  │
│ audio/   PLAUD.AI-Container, Ogg-Prüfung, Ogg-Opus-Demuxer (E-014)                                   │
│ speakers/ Sprecher-Datenbank, Zuordnung (E-011), Diarisierung zusammenführen (E-013)                 │
│ (geplant) Bibliothek/Datenbank, Transkript-Modell                                                    │
└──────────────────────────────────────────────────────────────────────────────────────────────────────┘
```

## Datenfluss einer Aufnahme

1. Plattform scannt, findet `PlaudAdvertisement` mit passender Seriennummer, verbindet GATT, stellt `PlaudLink` bereit.
2. `PlaudClient.unlock()` → `listRecordings()` → `download()` schreibt die Rohbytes fortlaufend in eine
   `.part`-Datei (`RecordingSink`). Abbruch → später mit `fromOffset` fortsetzen.
3. Nach dem Transfer: `PlaudAudioHeader` lesen, Inhaltsschlüssel per RSA entpacken, mit
   `PlaudAudioDecryptor` in Blöcken zu Ogg Opus entschlüsseln, mit `OggValidator` prüfen.
   Die Originaldatei bleibt erhalten, bis die Prüfung bestanden ist.
4. Transkription und Sprechererkennung: Opus → PCM 16 kHz (`OggOpusDemuxer` im Kern, Decoder der Plattform,
   E-014) → VAD → ASR → Segmentierung und Stimmabdrücke → Zuordnung zu bekannten Sprechern → Transkript speichern.

## Sicherheit und Datenschutz

- Privater RSA-Schlüssel: Keychain (iOS) bzw. Android-Keystore. Der Kern sieht ihn nur über `RsaPkcs1Decryptor`.
- Daten nur im App-Container, vom Backup ausgeschlossen (Android `data_extraction_rules.xml`; iOS:
  `isExcludedFromBackup`, bisher für den Modellordner umgesetzt).
- Android-App ohne `INTERNET`-Berechtigung. Die einmalige Einrichtung bekommt eine eigene, geprüfte Lösung (siehe E-002).
- Stimmabdrücke sind biometrische Daten (Art. 9 DSGVO): nur mit Einwilligung der Betroffenen anlegen,
  einzeln löschbar machen.

## Plattformgrenzen (recherchiert, nicht selbst gemessen)

- iOS: Bluetooth im Hintergrund über `bluetooth-central` und State Restoration; nach manuellem Beenden
  kein Neustart durch iOS. Lange Transkription im Hintergrund nur nutzergestartet
  (`BGContinuedProcessingTask`, iOS 26), ohne GPU.
- Android 15+: `dataSync`/`mediaProcessing`-Foreground-Services höchstens 6 h pro 24 h im Hintergrund.
