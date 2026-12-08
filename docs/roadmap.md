# Roadmap

## Phase 0: Fundament ✅

- [x] KMP-Projekt mit Android- und iOS-App, CI
- [x] Krypto (ChaCha20, Poly1305, AEAD), gegen RFC 8439 und JDK geprüft
- [x] Plaud-Protokoll 20: Pakete, Unlock, Handshake, Liste, Download (Zustandsautomaten)
- [x] PLAUD.AI-Container entschlüsseln, Ogg-Prüfung
- [x] Geräte-Simulator für End-to-End-Tests

## Phase 1: Gerät anbinden (wartet auf Testgerät)

- [x] Diagnose-Bildschirm Android: scannen, Advertisement auswerten, GATT-Dienste lesen, Bericht kopieren ([Anleitung](geraetediagnose.md))
- [ ] Diagnose am Testgerät ausführen
- [x] Diagnose-Bildschirm iOS: CoreBluetooth-Scan, GATT-Dienste lesen, Bericht kopieren (gleiche Auswertung wie Android)
- [x] Android-BLE-`PlaudLink`, iOS-CoreBluetooth-`PlaudLink` (E-016)
- [x] Schlüssel-Einrichtung mit Plaud-Login in der App, Ablage in Keystore/Keychain, RSA-Decryptor je Plattform (E-016)
- [x] Transfer mit Fortsetzen nach Abbruch, Originaldatei behalten, danach entschlüsseln und transkribieren;
  Bildschirm „Plaud-Rekorder“ in beiden Apps (E-016)
- [x] Android: Download läuft im Hintergrund weiter (Foreground-Service `connectedDevice`, E-016)
- [ ] iOS: Download im Hintergrund (`bluetooth-central`), erst nach Test am Gerät sinnvoll
- [ ] Am Gerät prüfen: siehe Liste in `plaud-protokoll.md`, dazu:
  - Login auf web.plaud.ai in der App (Cookie `pld_ut`, auch mit Google/Apple-Anmeldung)
  - Antworten von `sn-sign` und `gen_key` (Fernet, Region-Umleitung, ob `gen_key` jedes Mal ein neues Paar liefert)
  - Entsperren, Liste, Download einer langen Aufnahme mit echtem Verbindungsabbruch und Fortsetzen
  - Durchsatz (MTU, Schreibrate) und ob Status 2 („nimmt auf“) den Handshake blockiert
  - iOS: Schlüsselbund im AltStore-Build (die CI testet unsigniert ohne Schlüsselbund), Download bei gesperrtem Bildschirm
- [ ] Falls Flow Edition Protokoll 30 spricht: ECDH-Variante implementieren (wartet auf das Testgerät,
  Entscheidung des Nutzers 2026-12-08: nicht blind nach Quellen bauen)

## Phase 2: Transkription

- [x] Opus → PCM 16 kHz auf beiden Plattformen: gemeinsamer Ogg-Demuxer (überspringt den Plaud-Zusatz-Stream),
  Decoder des Systems (Android `MediaCodec`, iOS `AVAudioConverter`), E-014
- [ ] Echte Plaud-Datei am Gerät dekodieren (Zusatz-Stream, Paketlänge, Kanäle)
- [x] sherpa-onnx in Android einbinden, Testbildschirm, Emulator-Test (E-007)
- [x] Modell aufs Handy: Download-Seite, Release-ZIP, Deeplink, Import mit Prüfsummen (E-007)
- [x] VAD-Segmentierung für lange Aufnahmen (Silero VAD in der App, ±0,3 s Kontext, keine Längengrenze), E-009
- [x] sherpa-onnx auf iOS (xcframework), Modell-Import und Deeplink auf iOS, Simulator-Test (E-008)
- [x] CI baut unsignierte `.ipa` für AltStore Classic (Test ohne bezahlten Apple-Account), siehe `ios-altstore.md`
- [ ] `.ipa` per AltStore aufs iPhone, Transkription und Modell-Import am Gerät prüfen
- [x] Vergleich deutscher ASR-Modelle auf öffentlichem Testaudio (WER, Laufzeit, Speicher), siehe `benchmark.md`
- [ ] Favorit FastConformer DE (int8) auf echten Handys messen, Whisper large-v3-turbo als Gegenprobe
- [x] Hintergrundverarbeitung: Android Foreground-Service, iOS `BGContinuedProcessingTask`, Abbrechen (E-010)
- [ ] Hintergrundverarbeitung am Gerät prüfen (Android gesperrt, iOS mit AltStore-Bundle-ID)
- [x] Aufnahme in der App: mit dem Handy-Mikrofon aufnehmen (16 kHz mono WAV, direkt im ASR-Format), danach automatisch
  transkribieren; Liste mit Transkript, Neu-Transkribieren und Löschen; gemeinsame Ablage für Handy- und später
  Plaud-Aufnahmen (`core/recording`). Android Foreground-Service `microphone`, iOS Hintergrundmodus `audio` (E-012)
- [ ] Aufnahme am Gerät prüfen: Klang im Besprechungsraum, Aufnahme bei gesperrtem Bildschirm, Unterbrechung durch Anruf

## Phase 3: Sprechererkennung

- [x] Segmentierung (pyannote segmentation-3.0) und Stimmabdrücke (3D-Speaker CAM++ zh_en advanced) in beiden Apps,
  Vorschläge aus der Sprecher-Datenbank im Testbildschirm (E-013, Anleitung `sprechererkennung.md`)
- [ ] Sprechererkennung am Gerät messen (Zeit, Speicher bei 60 min) und Zusammenführen über 10-min-Stücke mit echten Aufnahmen prüfen
- [x] Erkennungs-Schwellwert abhängig von der Sprechdauer, vorläufig aus dem Benchmark (`RecognitionPolicy`, E-011)
- [ ] Schwellwert mit echten Aufnahmen kalibrieren
- [x] Lokale Sprecher-Datenbank mit Zuordnung über Schwellwert, Bestätigung durch den Nutzer: Kern (`SpeakerDatabase`, E-011)
- [x] Sprecher-Oberfläche in beiden Apps: Vorschläge bestätigen, Namen vergeben, Datei speichern; Sprecher auch in
  der Aufnahmeliste (`sprecher.tsv` je Aufnahme, E-015)
- [x] Einwilligung und Löschfunktion (DSGVO Art. 9): Kern (Stimmabdruck nur mit Einwilligung, Widerruf löscht ihn)
- [x] Einwilligung und Löschen in der Oberfläche (Bildschirm „Sprecher“, E-015)
- [ ] Sprecher-Oberfläche am Gerät prüfen (Android und iPhone)

## Phase 4: WLAN-Schnelltransfer

Wartet auf das Testgerät (Entscheidung des Nutzers 2026-12-08). Der Bluetooth-Befehl zum Öffnen des Hotspots
ist in keiner Quelle beschrieben und bräuchte eine Freigabe nach harter Regel 2.

- [ ] Protokoll aus [PD] am Gerät nachvollziehen, Hotspot-Beitritt, WebSocket-Server

## Phase 5: Muss-Funktionen für den Alltag

Auswahl des Nutzers (2026-12-08), in dieser Reihenfolge. Stand vorher: keine fertig; Fehlermeldungen und
Sprecher-Umbenennen teilweise vorhanden. Punkte 3–5 erst nach dem Merge der Plaud-Branches (gleiche Dateien:
`RecordingStore`, Aufnahmeliste).

- [x] App-Sperre: Face ID / Fingerabdruck (Gerätecode als Ausweichweg), Sperre nach Wechsel in den Hintergrund,
  Inhalt im App-Umschalter verdeckt; Dateischutzklasse geprüft und begründet (E-017)
- [ ] App-Sperre am Gerät prüfen (Face ID im AltStore-Build, Android-Gerätecode, App-Umschalter)
- [x] Klare Fehlerzustände: verständliche Meldungen statt Exception-Texten, freien Speicher vor Aufnahme und
  Download prüfen, abgebrochene Transkription an der Aufnahme vermerken, Rekorder getrennt
  (Kern `core/errors`, `transkription-status.txt`; „Erneut verbinden“ auf dem Plaud-Bildschirm)
- [ ] Fehlerzustände am Gerät prüfen (voller Speicher, Rekorder während des Downloads ausschalten)
- [x] Ansicht einer Aufnahme mit Abspielen und Mitlesen: Tippen auf einen Satz springt zur Stelle im Audio,
  aktueller Satz hervorgehoben (Kern `TranscriptFollower`; Plaud-Ogg wird für die Wiedergabe in eine temporäre
  WAV dekodiert, weil die Systemplayer den Zusatzstrom ablehnen)
- [ ] Wiedergabe am Gerät prüfen (Plaud-Ogg, Kopfhörer abziehen, Anruf während der Wiedergabe)
- [x] Transkript bearbeiten: Text je Satz korrigieren, Originalfassung behalten, Warnung vor „Neu transkribieren“,
  Titel der Aufnahme ändern (Sprecher umbenennen gibt es schon, E-015). Kern `TranscriptEdits`, Original in
  `transkript-original.tsv`, Zeiten bleiben unverändert
- [x] Suche über alle Transkripte (Kern `core/search/TranscriptSearch`, im Speicher, ohne Index), Filter nach
  Sprecher und Zeitraum (7 Tage, 30 Tage, 12 Monate), Treffer öffnet die Stelle
- [ ] Export und Teilen: TXT, SRT, VTT (Kern), PDF und Audio je Plattform. Braucht vorher eine Entscheidung
  zu harter Regel 1 (Daten verlassen die App nur auf ausdrücklichen Tipp des Nutzers)
- [ ] Später: verschlüsseltes Backup und Wiederherstellung (heute absichtlich von allen Backups ausgeschlossen;
  braucht eine eigene Entscheidung, betrifft Krypto-Regel 5)

## Später: UI/UX-Überarbeitung (auf Wunsch des Nutzers zurückgestellt)

Erst angehen, wenn der Nutzer es anstößt. Mit dem UI/UX-Skill (`ui-ux-pro-max`):

- [ ] Bestandsaufnahme: Screenshots aller Bildschirme aus Emulator (Android) und Simulator (iOS, CI)
- [ ] Design-Vorschlag: Farben, Typografie, Navigation, Material 3 bzw. SwiftUI-Konventionen, Barrierefreiheit
  (Kontrast, Schriftgröße, TalkBack/VoiceOver); Freigabe durch den Nutzer
- [ ] Umsetzung in beiden Apps nach Freigabe
