# Roadmap

Diese Roadmap ist die **gemeinsame Aufgabenliste** aller Agenten (und Menschen), die an Offscribe arbeiten
(Nutzer, 2026-12-08). Sie verhindert doppelte Arbeit.

## Regeln für die Aufgabenliste

Status steht vorne an jedem offenen Punkt:

- `[frei]`: kann jeder nehmen.
- `[in Arbeit: <Wer>, <Datum>, <Branch>]`: gehört dem Genannten. **Nicht anfassen**, auch nicht teilweise.
  Bei Bedarf beim Nutzer nachfragen.
- `[wartet: <worauf>]`: blockiert (Gerät, Entscheidung oder Freigabe des Nutzers). Nicht anfangen.
- Erledigt: `- [x]`, Status entfällt.

Ablauf vor jeder Code-Arbeit:

1. `git pull` auf `main`, dann hier prüfen, ob der Punkt `[frei]` ist.
2. Punkt auf `[in Arbeit: <Wer>, <Datum>, <Branch>]` setzen, **sofort** als eigenen kleinen Commit auf `main` pushen
   (nur diese Zeile; bei Konflikt rebasen und neu prüfen, ob noch frei). Erst danach Code schreiben.
3. Neue Aufgabe, die hier fehlt: erst als Punkt eintragen und markieren, dann anfangen.
4. Nach dem Merge: Punkt auf `- [x]` setzen und Status entfernen. Wer abbricht, setzt ihn zurück auf `[frei]`.

`<Wer>` ist ein fester, eindeutiger Name des Agenten (z. B. der Name seines Chats), damit man ihn ansprechen kann.

## Phase 0: Fundament ✅

- [x] KMP-Projekt mit Android- und iOS-App, CI
- [x] Krypto (ChaCha20, Poly1305, AEAD), gegen RFC 8439 und JDK geprüft
- [x] Plaud-Protokoll 20: Pakete, Unlock, Handshake, Liste, Download (Zustandsautomaten)
- [x] PLAUD.AI-Container entschlüsseln, Ogg-Prüfung
- [x] Geräte-Simulator für End-to-End-Tests

## Phase 1: Gerät anbinden (wartet auf Testgerät)

- [x] Diagnose-Bildschirm Android: scannen, Advertisement auswerten, GATT-Dienste lesen, Bericht kopieren ([Anleitung](geraetediagnose.md))
- [ ] **[wartet: Nutzer am Gerät]** Diagnose am Testgerät ausführen
- [x] Diagnose-Bildschirm iOS: CoreBluetooth-Scan, GATT-Dienste lesen, Bericht kopieren (gleiche Auswertung wie Android)
- [x] Android-BLE-`PlaudLink`, iOS-CoreBluetooth-`PlaudLink` (E-016)
- [x] Schlüssel-Einrichtung mit Plaud-Login in der App, Ablage in Keystore/Keychain, RSA-Decryptor je Plattform (E-016)
- [x] Transfer mit Fortsetzen nach Abbruch, Originaldatei behalten, danach entschlüsseln und transkribieren;
  Bildschirm „Plaud-Rekorder“ in beiden Apps (E-016)
- [x] Android: Download läuft im Hintergrund weiter (Foreground-Service `connectedDevice`, E-016)
- [x] iOS: Hintergrundzeit beim Laden (`beginBackgroundTask`, dazu `bluetooth-central`)
- [ ] **[wartet: Nutzer am Gerät]** iOS: Prüfen, ob das Laden beim App-Wechsel und bei gesperrtem Bildschirm weiterläuft
- [x] Plaud-Liste: einzelne Aufnahmen auswählen und laden, „Laden und abspielen“ für eine Aufnahme (nur Befehle 26/28),
  beide Apps; Attributbytes der Liste als „Zusatzbytes“ sichtbar
- [x] Plaud-Bildschirm
  (Nutzer, 2026-12-09): „Liste aktualisieren“ ohne neues Verbinden, NS/AGC-Byte aus dem Handshake anzeigen, ungefragte
  Meldungen des Rekorders protokollieren (für Aufnahmestatus). Nur lesend.
- [x] Aufnahmestart
  und -ende des Rekorders erkennen (Meldungen 20/23, am Gerät beobachtet): anzeigen, nach dem Ende Liste neu laden
- [ ] **[wartet: Entscheidung Nutzer]** Markierung aus der App setzen: die Plaud-App schickt dafür nichts an den Rekorder
  (Mitschnitt 2026-12-11), sie speichert Markierungen nur bei sich. Ginge in Offscribe also nur in der App, z. B.
  beim Mitlesen einer laufenden Aufnahme. Befehl 38 kommt beim Start mit einem Bereich, ist aber keine Markierung
- [x] Aufnahme am Rekorder starten/pausieren/fortsetzen/beenden (E-024) und Aufnahmemodus umstellen (E-030), in beiden
  Apps auf der Rekorder-Karte. Rauschunterdrückung: nicht freigegeben
- [x] Akku des Rekorders als Symbol mit Füllstand, Laden und Warnfarbe (Nutzer, 2026-12-11), in beiden Apps
- [x] Laufende Aufnahmezeit auf der Rekorder-Karte (beide Apps) und iOS-Live-Aktivität (Sperrbildschirm, Dynamic Island)
  nur während einer Aufnahme, am Rekorder oder mit dem iPhone (Nutzer, 2026-12-11, E-032)
- [x] Live-Aktivität und Aufnahmezeit am iPhone geprüft (Nutzer, 2026-12-11): AltStore installiert die Erweiterung mit,
  die Live-Aktivität funktioniert, die Zeit stimmt mit dem Rekorder überein
- [x] Live-Aktivität (iOS) mit Knöpfen Pause/Fortsetzen und Stopp und mitlaufendem Pegel wie in Sprachmemos
  (Nutzer, 2026-12-11, E-032); iPhone-Aufnahmen lassen sich pausieren
- [ ] **[wartet: Nutzer am Gerät]** Live-Aktivität: Knöpfe bei gesperrtem iPhone (iPhone-Aufnahme und Rekorder),
  Wellenform bei langer Aufnahme (drosselt iOS?), Pause in der App
- [x] Live-Aktivität (iOS): Rekorder-Aufnahme bei geschlossener App per Mitteilung melden, nach dem Stoppen
  Übertragung mit Fortschritt (Nutzer, 2026-12-12, E-032)
- [ ] **[wartet: Nutzer am Gerät]** Mitteilung „Rekorder nimmt auf“ bei geschlossener App und Übertragungsanzeige
  nach dem Stoppen am iPhone prüfen
- [x] Aufnahme mit Pause (aus der App) war nach dem Laden „nicht lesbar“ (Nutzer, 2026-12-11): Meldung nennt jetzt den
  technischen Grund, verkettete Ogg-Streams werden gelesen. Ursache am Gerät unbestätigt
- [x] Aufnahme mit Pause: am Gerät fehlt nach der Pause eine Ogg-Seite („sequence 14 after 12“, Nutzer 2026-12-11).
  Lücke (bis 2 Seiten) wird toleriert und mit verlorenen Frames gefüllt
- [x] Aufnahme mit Pause weiter nicht lesbar: „Ogg page after end of stream (page 30)“ (Nutzer, 2026-12-11). Stream-Ende
  mitten in der Datei und späte Seiten werden toleriert, Fehlermeldung zeigt die letzten Seitenköpfe
- [x] Aufnahme mit Pause am Gerät geprüft: lesbar (Nutzer, 2026-12-11)
- [ ] **[wartet: Nutzer am Gerät]** Rekorder-Karte prüfen: Start aus der App (nimmt der Rekorder wirklich auf? Offscribe
  schickt wie die Plaud-App nach dem Start 22), Pause/Fortsetzen/Beenden, Moduswechsel, Akku-Anzeige und Laden
- [ ] **[wartet: Nutzer am Gerät]** Firmware-Update V1.1.6 erst nach Test mit der jetzigen Firmware (ändert laut Hinweis die
  Verschlüsselung, evtl. Protokoll 30); vorher Diagnosebericht mit Protokollversion festhalten
- [x] Automatisch verbinden und neue Aufnahmen laden (Nutzer, 2026-12-10, E-025): Schalter „Automatisch übertragen“ auf dem
  Plaud-Bildschirm, verbindet in Reichweite ohne Tippen, bleibt verbunden, lädt nur Aufnahmen nach dem Einschalten.
  Android über Begleitgerät (`CompanionDeviceManager`), iOS über wartende Verbindung mit State Restoration. Nur Befehle 1/26/28
- [x] iOS: über den iBeacon des Rekorders wecken (Nutzer, 2026-12-10, E-027): Schalter (heute „Auch bei geschlossener App“) unter
  „Automatisch übertragen“, Standort „Immer“, Regionsüberwachung der zehn Beacon-UUIDs aus der Seriennummer
- [x] Texte zum Beacon-Wecken verständlich (Nutzer, 2026-12-10): Schalter „Auch bei geschlossener App“, kein „Beacon“,
  Standort erklärt
- [x] „Autom. App-Übertragung“ (Funksignal) des Rekorders aus Offscribe schalten (Nutzer, 2026-12-10, E-029): Befehl 8,
  Einstellung 0x31 aus dem Mitschnitt; iOS schreibt sie mit „Auch bei geschlossener App“. Prüfung am Gerät offen
- [x] iOS fragte Standort nur „Beim Verwenden“ ab, nicht „Immer“ (Nutzer, 2026-12-11): jetzt zweistufig (erst Beim
  Verwenden, dann sofort Immer), sonst Knopf zu den Einstellungen
- [ ] **[wartet: Nutzer am Gerät]** Standort-Abfrage prüfen: kommt nach „Beim Verwenden“ gleich die Frage nach „Immer“?
- [x] iOS verband nach längerer Zeit oder nach dem Schließen nicht von selbst (Nutzer, 2026-12-11): sucht jetzt beim Warten
  nach Dienst 0x504C, vergleicht die Seriennummer und verbindet mit der neuen Kennung (E-025, Nachtrag)
- [x] Automatisch verbinden nach längerer Pause und nach dem Wegwischen der App (iOS) funktioniert (Nutzer, 2026-12-12)
- [ ] **[frei]** Android: gleiches Problem mit wechselnder Adresse beim Begleitgerät prüfen (E-025, Nachtrag)
- [ ] **[wartet: Nutzer am Gerät]** Beacon-Wecken prüfen: Offscribe weggewischt, Aufnahme starten und stoppen, kommt
  die App von selbst? Auch nach einem Neustart. Sendet der Rekorder den Beacon weiter, wenn die Plaud-App kein Bluetooth
  mehr darf? Kommt er auch ohne laufende Aufnahme?
- [ ] **[wartet: Nutzer am Gerät]** Automatisch übertragen prüfen: Android-Dialog findet den Rekorder (nach Seriennummer),
  Wiederverbinden nach außer Reichweite, iPhone im Hintergrund und gesperrt, nach Wegwischen; Akku des Rekorders bei
  dauerhafter Verbindung; ob die Liste während einer Aufnahme die laufende Aufnahme zeigt
- [x] Fehler (Nutzer, 2026-12-09/12): Eine in der App gelöschte Plaud-Aufnahme galt weiter als „auf dem Handy“ und
  „Automatisch übertragen“ lud sie nach dem Neustart wieder. Gelöschte Plaud-Aufnahmen werden jetzt gemerkt
  (`DeletedPlaudRecordings`, E-025 Nachtrag), automatisch nicht mehr geladen, von Hand schon (PR 6). Am Gerät ungeprüft
- [x] Markierungen per Knopfdruck (Nutzer, 2026-12-09): `PTAG`-Pakete im Zusatz-Stream (`plaud-protokoll.md`), gespeichert als
  `markierungen.txt` (alte Aufnahmen werden beim Lesen der Liste nachgeholt), im Player als Fähnchen, im Transkript und in der Liste
- [x] „Zusatzbytes“ und „Dateidetails“ wieder entfernt (Tonqualität geklärt: 16 kHz mono, ~32 kbit/s)
- [x] Markierungen in der App am iPhone geprüft (Nutzer, 2026-12-10)
- [ ] **[wartet: Nutzer am Gerät]** Am Gerät prüfen: siehe Liste in `plaud-protokoll.md`, dazu:
  - Login auf web.plaud.ai in der App (Cookie `pld_ut`, auch mit Google/Apple-Anmeldung)
  - Antworten von `sn-sign` und `gen_key` (Fernet, Region-Umleitung, ob `gen_key` jedes Mal ein neues Paar liefert)
  - Entsperren, Liste, Download einer langen Aufnahme mit echtem Verbindungsabbruch und Fortsetzen
  - Durchsatz (MTU, Schreibrate) und ob Status 2 („nimmt auf“) den Handshake blockiert
  - iOS: Schlüsselbund im AltStore-Build (die CI testet unsigniert ohne Schlüsselbund), Download bei gesperrtem Bildschirm
- [x] Protokoll 22 (nach Firmware-Update am Testgerät, Nutzer 2026-12-16) annehmen: 20–29 wie 20 als RSA-Sitzung
  (`PlaudAdvertisement.isRsaSession`), ECDH-Startpaket 0xFE30 wird klar gemeldet. Am Gerät ungeprüft
- [ ] **[in Arbeit: Plaud-Verbindung mit Protokoll 22 reparieren, 2026-12-16, claude/project-thread-cvk4y3]** ECC-Sitzung für
  Firmware V1.1.6 / Protokoll 22 (E-035): Schritt 1 ECC-Kontoschlüssel abrufen (fertig), Schritt 2 Sitzung (auf main,
  probiert die Nonce-Varianten, am Gerät ungeprüft), Schritt 3 Container v2 (falls Aufnahmen nicht entschlüsselbar sind)
- [ ] **[wartet: Plaud-Testgerät]** Falls Flow Edition Protokoll 30 spricht: ECDH-Variante implementieren (wartet auf das Testgerät,
  Entscheidung des Nutzers 2026-12-08: nicht blind nach Quellen bauen)

## Phase 2: Transkription

- [x] Opus → PCM 16 kHz auf beiden Plattformen: gemeinsamer Ogg-Demuxer (überspringt den Plaud-Zusatz-Stream),
  Decoder des Systems (Android `MediaCodec`, iOS `AVAudioConverter`), E-014
- [ ] **[wartet: Nutzer am Gerät]** Echte Plaud-Datei am Gerät dekodieren (Zusatz-Stream, Paketlänge, Kanäle)
- [x] sherpa-onnx in Android einbinden, Testbildschirm, Emulator-Test (E-007)
- [x] Modell aufs Handy: Download-Seite, Release-ZIP, Deeplink, Import mit Prüfsummen (E-007)
- [x] VAD-Segmentierung für lange Aufnahmen (Silero VAD in der App, ±0,3 s Kontext, keine Längengrenze), E-009
- [x] sherpa-onnx auf iOS (xcframework), Modell-Import und Deeplink auf iOS, Simulator-Test (E-008)
- [x] CI baut unsignierte `.ipa` für AltStore Classic (Test ohne bezahlten Apple-Account), siehe `ios-altstore.md`
- [ ] **[wartet: Nutzer am Gerät]** `.ipa` per AltStore aufs iPhone, Transkription und Modell-Import am Gerät prüfen
- [x] Vergleich deutscher ASR-Modelle auf öffentlichem Testaudio (WER, Laufzeit, Speicher), siehe `benchmark.md`
- [ ] **[wartet: Nutzer am Gerät]** Favorit FastConformer DE (int8) auf echten Handys messen, Whisper large-v3-turbo als Gegenprobe
- [x] Bessere Transkriptionsmodelle (2026-12-08): neun Modelle auf freier Rede und Besprechungsraum verglichen
  (`benchmark.md`, zweite Runde); Cohere Transcribe 2 Nano (4 Bit) als zweites Modell in beiden Apps wählbar (E-022)
- [ ] **[wartet: Nutzer am Gerät]** Cohere Nano am Handy prüfen: Qualität (Geschwindigkeit und Speicher am iPhone 14
  gemessen, `benchmark.md`)
- [x] Testbildschirm: Messung zeigt das
  verwendete Sprachmodell (Android und iOS)
- [x] Zu viele Sprecher im Raum (E-023): Raum-Test im Benchmark, ähnliche Stimmen nach `RecognitionPolicy` zusammenlegen,
  „Zu viele?“ (Sprecherzahl) und „dieselbe Stimme wie“ in beiden Apps
- [ ] **[wartet: Nutzer am Gerät]** „Zu viele?“ an der 4-Personen-Aufnahme prüfen; echte beschriftete Raumaufnahmen für eine
  bessere automatische Regel
- [x] Bessere Sprechertrennung (E-026): Segmentierung aus pyannote community-1, Schwelle 0,75, Sprecher unter 10 s
  an den ähnlichsten größeren; Raum 15 → 8 %, CallHome 19 → 9 % DER (`docs/benchmark.md`). DiariZen: nicht kommerziell
- [ ] **[wartet: Nutzer am Gerät]** Sprechertrennung (E-026) am Gerät prüfen: Sprecherzahl in echten Besprechungen,
  Rechenzeit der größeren Segmentierung (5,9 MB statt 1,5 MB)
- [x] Hintergrundverarbeitung: Android Foreground-Service, iOS `BGContinuedProcessingTask`, Abbrechen (E-010)
- [ ] **[wartet: Nutzer am Gerät]** Hintergrundverarbeitung am Gerät prüfen (Android gesperrt, iOS mit AltStore-Bundle-ID)
- [x] Aufnahme in der App: mit dem Handy-Mikrofon aufnehmen (16 kHz mono WAV, direkt im ASR-Format), danach automatisch
  transkribieren; Liste mit Transkript, Neu-Transkribieren und Löschen; gemeinsame Ablage für Handy- und später
  Plaud-Aufnahmen (`core/recording`). Android Foreground-Service `microphone`, iOS Hintergrundmodus `audio` (E-012)
- [ ] **[wartet: Nutzer am Gerät]** Aufnahme am Gerät prüfen: Klang im Besprechungsraum, Aufnahme bei gesperrtem Bildschirm, Unterbrechung durch Anruf
- [x] Aufnahme in der App verbessern (Nutzer, 2026-12-11): Rauschunterdrückung (−6 dB) und Pegelanpassung auf dem Gerät,
  Schalter unter Einstellungen › Aufnahmen, beide Apps (E-031, Messung in `benchmark.md`)
- [ ] **[wartet: Nutzer am Gerät]** Rauschunterdrückung am Handy anhören: Lüftung/Brummen leiser? Stimmen natürlich? Pumpt der Pegel?

## Phase 3: Sprechererkennung

- [x] Segmentierung (pyannote segmentation-3.0) und Stimmabdrücke (3D-Speaker CAM++ zh_en advanced) in beiden Apps,
  Vorschläge aus der Sprecher-Datenbank im Testbildschirm (E-013, Anleitung `sprechererkennung.md`)
- [ ] **[wartet: Nutzer am Gerät]** Sprechererkennung am Gerät messen (Zeit, Speicher bei 60 min) und Zusammenführen über 10-min-Stücke mit echten Aufnahmen prüfen
- [x] Erkennungs-Schwellwert abhängig von der Sprechdauer, vorläufig aus dem Benchmark (`RecognitionPolicy`, E-011)
- [ ] **[wartet: echte Aufnahmen]** Schwellwert mit echten Aufnahmen kalibrieren
- [x] Lokale Sprecher-Datenbank mit Zuordnung über Schwellwert, Bestätigung durch den Nutzer: Kern (`SpeakerDatabase`, E-011)
- [x] Sprecher-Oberfläche in beiden Apps: Vorschläge bestätigen, Namen vergeben, Datei speichern; Sprecher auch in
  der Aufnahmeliste (`sprecher.tsv` je Aufnahme, E-015)
- [x] Einwilligung und Löschfunktion (DSGVO Art. 9): Kern (Stimmabdruck nur mit Einwilligung, Widerruf löscht ihn)
- [x] Einwilligung und Löschen in der Oberfläche (Bildschirm „Sprecher“, E-015)
- [ ] **[wartet: Nutzer am Gerät]** Sprecher-Oberfläche am Gerät prüfen (Android und iPhone)
- [x] Eigenes Stimmprofil (Nutzer, 2026-12-10, E-028): „Deine Stimme“ im Reiter Sprecher und Einstellungen → Meine Stimme,
  ~30 s Text vorlesen, sicherer Treffer zeigt gleich den eigenen Namen (beide Apps)
- [ ] **[wartet: Nutzer am Gerät]** Eigene Stimme am Gerät prüfen: Einsprechen, Erkennung in Plaud- und Handy-Aufnahmen

## Phase 4: WLAN-Schnelltransfer

Wartet auf das Testgerät (Entscheidung des Nutzers 2026-12-08). Der Bluetooth-Befehl zum Öffnen des Hotspots
ist in keiner Quelle beschrieben und bräuchte eine Freigabe nach harter Regel 2.

- [ ] **[wartet: Plaud-Testgerät]** Protokoll aus [PD] am Gerät nachvollziehen, Hotspot-Beitritt, WebSocket-Server

## Phase 5: Muss-Funktionen für den Alltag

Auswahl des Nutzers (2026-12-08), in dieser Reihenfolge. Stand vorher: keine fertig; Fehlermeldungen und
Sprecher-Umbenennen teilweise vorhanden. Punkte 3–5 erst nach dem Merge der Plaud-Branches (gleiche Dateien:
`RecordingStore`, Aufnahmeliste).

- [x] App-Sperre: Face ID / Fingerabdruck (Gerätecode als Ausweichweg), Sperre nach Wechsel in den Hintergrund,
  Inhalt im App-Umschalter verdeckt; Dateischutzklasse geprüft und begründet (E-017)
- [ ] **[wartet: Nutzer am Gerät]** App-Sperre am Gerät prüfen (Face ID im AltStore-Build, Android-Gerätecode, App-Umschalter)
- [x] App-Sperre erweitern: wählbare Verzögerung Sofort / 1 min / 5 min in beiden Apps, Einschalten erst nach
  erfolgreicher Face-ID-/Fingerabdruck-Prüfung (E-017). Android-Oberfläche bleibt unter der Sperre bewusst
  ungeladen (siehe E-017).
- [x] Klare Fehlerzustände: verständliche Meldungen statt Exception-Texten, freien Speicher vor Aufnahme und
  Download prüfen, abgebrochene Transkription an der Aufnahme vermerken, Rekorder getrennt
  (Kern `core/errors`, `transkription-status.txt`; „Erneut verbinden“ auf dem Plaud-Bildschirm)
- [ ] **[wartet: Nutzer am Gerät]** Fehlerzustände am Gerät prüfen (voller Speicher, Rekorder während des Downloads ausschalten)
- [x] Ansicht einer Aufnahme mit Abspielen und Mitlesen: Tippen auf einen Satz springt zur Stelle im Audio,
  aktueller Satz hervorgehoben (Kern `TranscriptFollower`; Plaud-Ogg wird für die Wiedergabe in eine temporäre
  WAV dekodiert, weil die Systemplayer den Zusatzstrom ablehnen)
- [ ] **[wartet: Nutzer am Gerät]** Wiedergabe am Gerät prüfen (Plaud-Ogg, Kopfhörer abziehen, Anruf während der Wiedergabe)
- [x] Beim Abspielen das
  gerade gesprochene Wort markieren und mitscrollen (Wort-Zeitstempel aus sherpa-onnx, sonst geschätzt)
- [x] Fortschrittsanzeige des Players als Wellenform mit Sprach-Spitzen (Kern `core/audio/Waveform`, Pausen
  zwischen Transkript-Sätzen gedimmt, aktueller Satz hinterlegt, Tippen/Ziehen springt), 10 s zurück/vor,
  Geschwindigkeit 1–2×, Dunkelmodus, TalkBack/VoiceOver, beide Apps (Nutzer, 2026-12-08)
- [x] Transkript bearbeiten: Text je Satz korrigieren, Originalfassung behalten, Warnung vor „Neu transkribieren“,
  Titel der Aufnahme ändern (Sprecher umbenennen gibt es schon, E-015). Kern `TranscriptEdits`, Original in
  `transkript-original.tsv`, Zeiten bleiben unverändert
- [x] Suche über alle Transkripte (Kern `core/search/TranscriptSearch`, im Speicher, ohne Index), Filter nach
  Sprecher und Zeitraum (7 Tage, 30 Tage, 12 Monate), Treffer öffnet die Stelle
- [x] Export und Teilen: TXT, SRT, VTT (Kern `core/export`), PDF und Audio je Plattform, über das Teilen-Menü auf
  ausdrücklichen Tipp (E-018, Entscheidung des Nutzers vom 2026-12-08)
- [ ] **[wartet: Nutzer am Gerät]** Teilen am Gerät prüfen (Teilen-Menü, PDF-Ansicht, Plaud-Ogg in anderen Apps)
- [x] Audio-Dateien
  importieren (Nutzer, 2026-12-08): Dateiauswahl neben „Aufnehmen“ und „Öffnen mit“/Teilen an Offscribe, beide Apps;
  Kopie in die Ablage, danach transkribieren wie eine Aufnahme (E-021)
- [ ] **[wartet: Nutzer am Gerät]** Import am Gerät prüfen (Teilen aus WhatsApp/Sprachmemos, „Öffnen mit“, Ogg/Opus im iOS-Picker, eine Stunde MP3)
- [x] Mehrere Aufnahmen verbinden (Nutzer, 2026-12-11, E-033): auswählen, Reihenfolge und Titel festlegen, zu einer
  Aufnahme verbinden mit Transkript, Korrekturen, Sprechern und Markierungen; Originale bleiben (in der Liste
  ausgeblendet), „In Teile trennen“ übernimmt Korrekturen und Sprecher-Namen zurück, beide Apps
- [ ] **[wartet: Nutzer am Gerät]** Verbinden am Gerät prüfen (Plaud- und Handy-Aufnahmen gemischt, Trennen, lange Aufnahmen)
- [ ] **[wartet: Entscheidung des Nutzers]** Später: verschlüsseltes Backup und Wiederherstellung (heute absichtlich von allen Backups ausgeschlossen;
  braucht eine eigene Entscheidung, betrifft Krypto-Regel 5)

## Phase 6: Zusammenfassungen mit lokalem LLM

Vom Nutzer am 2026-12-08 angestoßen. Recherche (AI Edge Gallery, PocketPal): Empfehlung LiteRT-LM auf beiden
Plattformen, llama.cpp als Ausweichweg; Startmodell Gemma 4 E2B (Apache 2.0, 2,6 GB, ab 8 GB RAM). Alles offline,
Modell über Download-Seite und Import wie bei ASR (harte Regel 1, kein Netzwerkcode).

- [x] Entscheidung „Lokales LLM für Zusammenfassungen“: LiteRT-LM, llama.cpp nur als Ausweichweg (E-020)
- [ ] **[frei]** Spike Android: Gemma 4 E2B mit `litertlm-android` laden, eine Zusammenfassung erzeugen, Zeit und Speicher messen
- [ ] **[frei]** Spike iOS in der CI: LiteRT-LM (Swift-Paket oder C-API) bauen, gleiche Messung; Swift-API ist noch Vorschau
- [ ] **[frei]** `bench/`: deutsche Zusammenfassungen von 2–3 kleinen Modellen vergleichen (fehlende Punkte, Erfundenes, Sprecher, Dauer)
- [ ] **[frei]** Kern: Abschnittsplaner (an Sprecherwechseln, ~2.000–3.000 Tokens) und Prompt-Vorlagen (Kurzfassung,
  Entscheidungen, Aufgaben mit Person), Zusammenfassen erst je Abschnitt, dann gesamt; Zwischenstände speichern
- [ ] **[frei]** In beiden Apps: Zusammenfassung nach dem Transkribieren im Hintergrundjob (E-010), RAM-Prüfung vor dem
  Laden, Modell danach entladen, Ausgabe live anzeigen, Abbrechen; Modelle vom iCloud-Backup ausnehmen

## UI/UX-Überarbeitung

Vom Nutzer am 2026-12-08 angestoßen. Mit dem UI/UX-Skill (`ui-ux-pro-max`):

- [x] Bestandsaufnahme und Vorschläge (im Code, Nutzer hat alle fünf Vorschläge freigegeben)
- [x] Design-Vorschlag: Farben, Typografie, Navigation, Material 3 bzw. SwiftUI-Konventionen, Barrierefreiheit
  (Kontrast, Schriftgröße, TalkBack/VoiceOver); Freigabe durch den Nutzer
- [x] Umsetzung in beiden Apps (Nutzer, 2026-12-08: alle fünf Vorschläge umsetzen, mehrere PRs):
  - [x] Navigation: untere Leiste Aufnahmen / Sprecher / Einstellungen; App-Sperre, Sprachmodell,
    Plaud, Diagnose und Test unter Einstellungen; Android mit Titelleisten. Eigene Ansicht pro Aufnahme
    (Liste nur mit Titel, Datum, Dauer, Status, Vorschau; Aktionen im Menü der Aufnahme), Aufnahme-Knopf fest
  - [x] Leere Zustände und erster Start (Modell einrichten, aufnehmen, Plaud verbinden)
  - [x] Aussehen: eigene Farben, Dunkelmodus (Android auch dynamische Farben), App-Icon, Meldungen als
    Snackbar/Banner, gleiche Begriffe auf beiden Plattformen
  - [x] Barrierefreiheit: Beschreibungen für TalkBack/VoiceOver, Schriftgröße bis 200 %, Kontrast
  - [x] Screenshot-Tests Android ohne Emulator, iOS-Screenshots aus der CI
- [x] Laufende Transkription nicht mehr in der Aufnahmeliste ausschreiben (Nutzer, 2026-12-09): Zeile zeigt nur Stufe
  und Fortschrittsbalken, der Live-Text wächst in der Ansicht der Aufnahme (mit Abbrechen, Mitscrollen); nach dem Stoppen
  einer Aufnahme oder dem Import einer einzelnen Datei öffnet sich die Aufnahme selbst, beide Apps. Am Gerät ungeprüft
- [x] Fehler am iPhone (Nutzer, 2026-12-09): „Bestätigen“ im Sprecher-Blatt der Aufnahme aktualisierte die Liste nicht;
  nach der Transkription zeigte die Aufnahme-Ansicht fälschlich „Transkription unterbrochen (App wurde beendet)“.
  Ursache: die Ansicht bekam Aufnahme und Sprecher beim Öffnen als festen Stand; jetzt liest sie beides aus dem Modell
- [x] Fehler am iPhone (Nutzer, 2026-12-09): Gerätediagnose schloss die App, sobald ein Gerät mit Herstellerdaten
  angezeigt wurde. Ursache laut Absturzbericht: `swift_dynamicCastFailure` beim Sortieren von
  `ScanObservation.manufacturerData` in Swift (Schlüssel kommen als `NSNumber`, nicht `KotlinInt`). Die Zeilen baut
  jetzt `PlaudDiagnostics.manufacturerLines`; dazu höchstens ein Bluetooth-Update pro Gerät und Sekunde und UI-Test
  `testDeviceDiagnosisStaysOpen`
- [x] Fehler am iPhone (Nutzer, 2026-12-09): Bestätigung „Aufnahme löschen?“ erschien als Popover mitten über dem
  Player. Die Dialoge hängen jetzt am auslösenden Knopf („…“-Menü, Teilen, Original wiederherstellen). Am Gerät ungeprüft
- [x] Kontrast im Dunkelmodus (Nutzer, 2026-12-11): iOS-Hauptknöpfe mit eigenem Stil (`FilledButtonStyle`, dunkle
  Schrift auf hellem Türkis, 7,7:1 statt 1,7:1), Status-, Warn- und Erfolgsfarben mit WCAG AA in hell und dunkel
  (iOS `UI/Theme.swift`, Android `StatusColors`). Rekorder-Karte neu: runde Bedienknöpfe, Status als Kapsel, Modus als
  Segmente (Leistung/Adaptiv/Sparmodus), Gerätedetails eingeklappt. iOS-Dunkelmodus nur am Gerät prüfbar (der
  CI-Simulator schaltet nicht um)
- [x] Plaud-Bildschirm eigenständig
  (Nutzer, 2026-12-11): Zurück aus dem Plaud-Bildschirm landete in den Einstellungen (iOS öffnet ihn im Reiter
  Einstellungen). Plaud ist jetzt ein eigener Reiter „Rekorder“ in beiden Apps (E-019, Nachtrag); Android bietet nach
  dem Verlassen des Reiters „Erneut verbinden“ an. Am Gerät ungeprüft
- [x] Rekorder-Reiter aufräumen und nach Nutzersicht ordnen (Nutzer, 2026-12-12), beide Apps (PR 9): Rekorder-Karte,
  Übertragung, Liste, Einstellungen (Automatisch übertragen, Aufnahmemodus), unten Details und Trennen. Am Gerät ungeprüft
- [ ] **[in Arbeit: Rekorder-Ansicht neu gestalten, 2026-12-12, claude/project-thread-5em3xo]** Android-Referenzbilder
  `plaud-rekorder*.png` nach PR 9 neu aufnehmen (CI-Schritt Roborazzi bis dahin rot)
- [ ] **[wartet: Nutzer am Gerät]** Neue Oberfläche am Gerät prüfen (Reiter, Aufnahme-Ansicht, Dunkelmodus, App-Icon, TalkBack/VoiceOver, große Schrift)
- [x] iOS-Screenshots zeigen überall die App-Sperre (Gerätecode-Abfrage im Simulator, Hinweis des Nutzers
  2026-12-08): im UI-Test die Sperre über das Argument-Domain von `UserDefaults` abschalten (Launch-Argument mit dem
  Schlüssel aus `AppLockModel.enabledKey`, Wert `<false/>`, weil `NO` als String ankommt), ohne Testschalter im App-Code (PR 5)
