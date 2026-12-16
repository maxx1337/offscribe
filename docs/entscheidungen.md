# Entscheidungen

Kurz festgehaltene Architekturentscheidungen. Neue Einträge unten anhängen, alte nicht umschreiben,
sondern mit einem neuen Eintrag ablösen.

## E-001: Kotlin Multiplatform für die gemeinsame Logik, native Oberflächen (2026-12-06)

**Entscheidung:** Protokoll, Krypto, Audio-Container und später Datenbank und Sprecher-Zuordnung in
Kotlin Multiplatform (`shared/`). UI nativ: SwiftUI und Jetpack Compose. Bluetooth, WLAN, sichere
Schlüsselablage, Hintergrundarbeit und ML-Laufzeit nativ pro Plattform.

**Gründe:** Die Kernlogik ist unter Linux per JVM testbar, das ist für KI-Agenten der entscheidende
Vorteil. Die kritischen Teile brauchen ohnehin native APIs; Flutter oder React Native würden eine
Brückenschicht hinzufügen, ohne sie zu ersparen.

**Folgen:** iOS-Builds nur auf macOS (CI-Runner). Swift-Code ist dünn zu halten.

## E-002: Einmalige Schlüssel-Einrichtung über das Plaud-Konto (2026-12-06)

**Entscheidung:** Signatur (`sn-sign`) und RSA-Schlüsselpaar (`gen_key`) werden einmalig mit dem
Plaud-Login des Nutzers geholt. Danach kein Kontakt zu Plaud. Es wird kein Audio übertragen.

**Gründe:** Der Rekorder gibt ohne diese Werte keine Aufnahmen heraus, und seine Dateien sind mit dem
Kontoschlüssel verschlüsselt. Einen Weg ohne Konto gibt es nach heutigem Stand nicht.
Vom Nutzer am 2026-12-06 akzeptiert.

**Offen:** Umsetzung (In-App-Webansicht vs. separates Einrichtungswerkzeug), damit die Haupt-App ohne
Internetberechtigung auskommen kann. *Entschieden in E-016: Login in der App, `INTERNET` nur dafür.* Die Option "Sync in idle" am Rekorder muss aus sein, sonst lädt das
Gerät selbst per WLAN in die Plaud-Cloud.

## E-003: Kein offizielles Plaud-SDK (2026-12-06)

**Entscheidung:** Eigene Protokoll-Implementierung statt `Plaud-AI/plaud-sdk-public`.

**Gründe:** Das SDK ist proprietär, braucht einen Partner-Account und zur Laufzeit ein Cloud-Token.
Ob es Daten an Plaud sendet, ist nicht prüfbar. Die Beispiel-App löscht Aufnahmen nach dem Sync vom Gerät.

## E-004: Krypto in reinem Kotlin (2026-12-06)

**Entscheidung:** ChaCha20, Poly1305 und ChaCha20-Poly1305 sind in `commonMain` selbst implementiert.
RSA bleibt Plattformcode.

**Gründe:** Es gibt keine gemeinsame Krypto-API für JVM, Android und Kotlin/Native, und Apples CryptoKit
ist aus Kotlin nicht direkt nutzbar. Plaud braucht außerdem rohes ChaCha20 mit frei wählbarem Zähler.
Die Implementierung ist gegen die RFC-8439-Vektoren und in Zufallstests gegen die JDK-Implementierung geprüft.

## E-005: Mindestversionen (2026-12-06)

iOS 26 (iPhone 14 unterstützt; nötig für `BGContinuedProcessingTask` und SpeechAnalyzer als Option).
Android minSdk 31 (Android 12, neues Bluetooth-Berechtigungsmodell), compileSdk 37.

## E-006: Interner Vertrieb (2026-12-06)

Nur intern, kein öffentlicher App-Store-Vertrieb. Android per APK, iOS per TestFlight
(Apple-Developer-Account fehlt noch).

## E-007: Spracherkennung mit sherpa-onnx und FastConformer DE (2026-12-07)

> Ergänzt durch E-022: sherpa-onnx 1.13.4 (aus `csukuangfj2/sherpa-onnx-libs`), mehrere Modelle zur Auswahl.

**Entscheidung:** Android nutzt sherpa-onnx 1.12.21 als vorkompilierte AAR mit dem Modell NVIDIA
`stt_de_fastconformer_hybrid_large_pc` (Transducer, int8, 136 MB). Grundlage ist `docs/benchmark.md`.

**Bezug der Bibliothek:** sherpa-onnx veröffentlicht keine Maven-Pakete. Der Maintainer spiegelt die
Release-AARs auf Hugging Face (`csukuangfj/sherpa-onnx-libs`). Gradle lädt die Datei von einem festen
Commit (`da78432e…`) und prüft zusätzlich ihre SHA-256 (`4ce353cd…43e74ef`, Task `verifySherpaOnnxAar`).
Die Bibliotheken sind auf 16-KB-Seiten ausgerichtet (geprüft mit `readelf` und `zipalign -P 16`).
Die App enthält nur `arm64-v8a` (Handys) und `x86_64` (Emulator).

**Versionsabstand:** Der Benchmark lief mit sherpa-onnx 2.0.3 (Python), die neueste gespiegelte
Android-AAR ist 1.12.21. Der Emulator-Test vergleicht die Ausgabe mit der von 2.0.3. Einziger beobachteter Unterschied: 1.12.21 setzt Leerzeichen vor Satzzeichen ("Ende , nur"); `TranscriptText.normalize` entfernt sie.

**Wie das Modell aufs Handy kommt (entschieden 2026-12-07):** Download im Browser, Import in der App.
Die App bleibt ohne `INTERNET`-Berechtigung (E-001).
1. "Modell herunterladen" öffnet https://maxx1337.github.io/offscribe-models/ im Browser.
2. Die Seite bietet eine ZIP aus dem GitHub-Release von `maxx1337/offscribe-models`. Ein Workflow baut sie
   reproduzierbar aus der festen Hugging-Face-Revision (ZIP-SHA-256 `24c5b725…bff2d`, lokal und in der CI gleich).
3. "Offscribe öffnen" auf der Seite ist der Deeplink `offscribe://modell-import`. Er öffnet nur das
   Dateifenster, er trägt keine Daten.
4. Die App importiert die ZIP oder die vier Einzeldateien (`ModelInstaller`): nur bekannte Dateinamen,
   Größe begrenzt, SHA-256 gegen die in der App eingebauten Werte (`AsrModelSpec`). Erst wenn alles stimmt,
   ersetzt es eine alte Installation. Danach bietet die App an, die heruntergeladene ZIP zu löschen.

Vertrauensanker sind die Prüfsummen in der App, nicht die Seite oder das Release. Die Original-Links zu
Hugging Face stehen als Ausweichweg auf der Seite. Verworfen: Modell im APK (220 MB, jedes Update lädt es neu)
und Download in der App (bräuchte `INTERNET`). Für Entwickler bleibt `adb push` möglich.

**Noch nicht gelöst:** Lange Aufnahmen brauchen eine VAD-Segmentierung (Silero VAD). Der Testbildschirm
verarbeitet höchstens 300 s am Stück. iOS bindet sherpa-onnx später als xcframework ein.

## E-008: sherpa-onnx auf iOS, Modell-Import und Test per AltStore Classic (2026-12-07)

**Bibliothek:** iOS nutzt dieselbe sherpa-onnx-Version wie Android (1.12.21), als statische xcframeworks
(`sherpa-onnx.xcframework`, `onnxruntime.xcframework`) aus dem Release-Archiv `sherpa-onnx-v1.12.21-ios.tar.bz2`.
Es gibt kein Swift-Paket des Projekts. Wie bei Android kommt die Datei vom Hugging-Face-Spiegel des
Maintainers (`csukuangfj/sherpa-onnx-libs`) von einem festen Commit (`6fb85123…`), SHA-256 `5db7eac2…d3d9c4`
(Werte von der Hugging-Face-Dateiseite, die CI prüft sie bei jedem Lauf). `scripts/fetch-sherpa-onnx-ios.sh` legt
die Frameworks und den Header `c-api.h` nach `iosApp/Vendor/` (nicht im Repo). Swift ruft die C-API über einen
Bridging-Header auf (`Asr/SpeechToText.swift`), mit denselben Einstellungen wie Android (greedy search, 4 Threads, CPU).

**Modell-Import:** Gleicher Weg wie E-007: Download-Seite in Safari, Deeplink `offscribe://modell-import`
(`CFBundleURLTypes`) öffnet nur den Import-Bildschirm und das Dateifenster. Die App nimmt die ZIP, den von der
Dateien-App entpackten Ordner oder die vier Einzeldateien. Die Prüfsummen kommen aus `AsrModelSpec` im
gemeinsamen Kotlin-Code; die Prüf- und Importlogik selbst ist in Swift (`Asr/ModelInstaller.swift`), weil
`ModelInstaller` (Kotlin) auf `java.io` und `java.util.zip` beruht, die es unter Kotlin/Native nicht gibt.
Die Swift-Fassung liest nur ungepackte ZIP-Einträge (`zip -0`, so baut `offscribe-models` die ZIP) und lehnt
komprimierte ZIPs mit Hinweis ab. Tests: `iosApp/OffscribeTests` (synthetische Dateien, in der CI im Simulator).
Das Modell liegt in Application Support und ist vom Backup ausgeschlossen (`isExcludedFromBackup`).
iOS kennt keine `INTERNET`-Berechtigung; die App enthält keinen Netzwerkcode, sie öffnet nur Safari.

**Verteilung zum Testen:** Ohne bezahlten Apple-Account (E-006 sieht TestFlight vor, das braucht ihn) baut die
CI eine unsignierte `.ipa` (Release, arm64). AltStore Classic signiert sie mit einer kostenlosen Apple-ID;
die Signatur gilt 7 Tage und wird von AltStore erneuert. Anleitung: `docs/ios-altstore.md`.

## E-009: Lange Aufnahmen mit VAD, kleine Modelle in der App (2026-12-07)

**Anlass:** Ein Durchgang über 219 s brauchte auf dem iPhone 14 1,9 GB Speicher (RTF 0,072). Der Bedarf wächst
mit der Länge; Meetings von 50 min gehen so nicht.

**Entscheidung:** Aufnahmen werden in Stücken verarbeitet. Silero VAD (über sherpa-onnx) schneidet das 16-kHz-Audio
an Pausen, ein Stück ist höchstens 20 s lang. Jedes Stück bekommt bis zu 0,3 s Kontext aus der Aufnahme davor und
danach, aber höchstens die halbe Pause zum Nachbarstück, damit kein Wort doppelt erkannt wird (`SegmentPlanner`).
Werte wie im Benchmark (`bench/offbench/asr.py`, ±0,3 s laut `bench/tools/longform_padding.py` für FastConformer
6,8 % → 6,0 % WER). Audio wird streamend gelesen (Android `MediaCodec`, iOS `AVAudioConverter`), nur das noch
benötigte Audio bleibt im Speicher. Damit entfällt die Grenze von 300 s. Gemeinsam (`commonMain`): Einstellungen,
`SegmentPlanner`, `Resampler` (Android), Zeitstempel-Format. Die Abläufe selbst sind je Plattform klein gehalten
(`LongFormTranscriber` in Kotlin und Swift), weil große Audio-Arrays zwischen Swift und Kotlin teuer zu kopieren sind.

**Kleine Modelle in der App:** Modelle unter 10 MB liegen direkt in der App, damit der Nutzer sie nicht laden muss
(Wunsch des Nutzers, 2026-12-07). Sie werden beim Bauen von einer festen Hugging-Face-Revision geladen, per
SHA-256 geprüft und nie committet: Android-Task `fetchSileroVad` (Gradle, generierte Assets), iOS
`scripts/fetch-sherpa-onnx-ios.sh` (Ressource im App-Bundle). Die App prüft sie zur Laufzeit noch einmal gegen
`BundledModels` (gemeinsamer Code). Bisher: Silero VAD (`csukuangfj/vad`, Revision `fba88cd2…`, 1,8 MB, MIT; dieselbe
Datei wie im Benchmark). Große Modelle (Sprachmodell, 136 MB) bleiben beim Download (E-007).

**Offen:** Verarbeitung im Hintergrund, gelöst mit E-010.

## E-010: Transkription im Hintergrund (2026-12-07)

**Anlass:** Ein Meeting von 50 min braucht auf dem iPhone 14 grob 4 min (RTF 0,072, E-009). So lange soll niemand
die App offen und den Bildschirm an halten müssen.

**Android:** Die Transkription gehört nicht mehr dem Bildschirm, sondern dem Prozess (`TranscriptionJob`, eine zur
Zeit). Ein Foreground-Service (`TranscriptionService`) hält den Prozess am Leben, mit Mitteilung (Dateiname,
Fortschritt, „Abbrechen“) und Partial-Wake-Lock, damit die CPU bei gesperrtem Bildschirm weiterläuft. Typ
`mediaProcessing` ab Android 15 (gedacht für das Umwandeln von Medien, Grenze 6 h pro Tag), darunter `dataSync`.
Berechtigungen: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `FOREGROUND_SERVICE_MEDIA_PROCESSING`,
`WAKE_LOCK`, `POST_NOTIFICATIONS` (ab Android 13 gefragt; ohne sie läuft die Transkription trotzdem, nur ohne
sichtbare Mitteilung). Keine davon erlaubt Netz; `INTERNET` bleibt draußen (E-002).

**iOS:** `BGContinuedProcessingTask` (ab iOS 26): Die App bittet beim Start der Transkription darum, weiterlaufen zu
dürfen, iOS zeigt den Fortschritt (Live Activity) und einen Stopp-Knopf. Die Arbeit selbst startet immer sofort in
der App, die Aufgabe ist nur eine Schicht darüber; startet iOS sie nicht, läuft die Transkription, solange die App
offen ist, und der Bildschirm bleibt dann wie bisher an (Rat von Apple: developer.apple.com/forums/thread/807370).
Je Durchgang ein eigener Bezeichner `<Bundle-ID>.transcription.<UUID>` mit eigenem Handler, angemeldet direkt vor
dem Einreichen; Platzhalter-Handler lässt iOS nicht zu (developer.apple.com/forums/thread/799126).
`BGTaskSchedulerPermittedIdentifiers` erlaubt `$(PRODUCT_BUNDLE_IDENTIFIER).transcription.*`. Passt die Bundle-ID
zur Laufzeit nicht dazu (z. B. wenn ein Sideloading-Werkzeug sie ändert), meldet die App die Aufgabe gar nicht erst an,
weil iOS bei einem unerlaubten Bezeichner abstürzt, und zeigt einen Hinweis. Wischt man die App im App-Umschalter weg,
endet die Transkription ohne Rückmeldung (Verhalten von iOS).

**Datenschutz:** Mitteilung und iOS-Fortschrittsanzeige zeigen nur Dateiname und Prozent, nie Text aus dem Transkript.

**Unbestätigt:** Ob AltStore Classic die Bundle-ID ändert und iOS die Aufgabe dann ablehnt, und wie lange iOS eine
solche Aufgabe auf dem iPhone 14 laufen lässt. Beides zeigt erst der Test am Gerät.

**Offen:** Verarbeitung im Hintergrund. Bis dahin hält der Testbildschirm den Bildschirm an und die App muss offen bleiben.

## E-011: Sprecher-Datenbank und Zuordnung im gemeinsamen Kern (2026-12-07)

**Entscheidung:** Sprecher, Einwilligungen und Stimmabdrücke verwaltet `SpeakerDatabase` in `commonMain`
(`core/speakers`), reine Logik ohne I/O, unter Linux getestet. Die Plattformen liefern später nur die Cluster einer
Aufnahme (Embedding und Sprechdauer) und speichern die Datei (`SpeakerDatabaseCodec`).

**Zuordnung:** Kosinus des Cluster-Embeddings zum Zentroid jedes Sprechers. Zentroid = normierte Summe der normierten
Embeddings aller bestätigten Cluster, genau wie im Benchmark (`bench/offbench/diarize.py`). Gespeichert werden nur diese
Summe und die Anzahl, keine einzelnen Embeddings. In einer Aufnahme bekommt jeder Sprecher höchstens einen Cluster
(gierig nach Ähnlichkeit). Die Datenbank **schlägt nur vor**; übernommen wird erst, wenn der Nutzer bestätigt (`confirm`).

**Schwelle nach Sprechdauer** (`RecognitionPolicy`): unter 2 s kein Vorschlag; 3 s → 0,45; ab 30 s → 0,80; dazwischen
linear über log(Dauer). Unter 10 s heißt ein Treffer nur „vorläufig“. Die Endpunkte stammen aus `benchmark.md`
(CAM++ zh_en, synthetische Meetings: 3 s 0,41–0,49, ganze Cluster 0,73–0,89). Kurvenform und die Grenzen 2 s und 10 s
sind gesetzt, nicht gemessen. **Mit echten Plaud-Aufnahmen neu kalibrieren** (Roadmap Phase 3).

**Einwilligung (DSGVO Art. 9):** Ein Sprecher kann nur mit Namen existieren. Einen Stimmabdruck gibt es nur mit
eingetragener Einwilligung (Zeitpunkt und Vermerk, wie sie gegeben wurde). Widerruf löscht den Stimmabdruck sofort,
Name und ID bleiben für vorhandene Transkripte. Löschen: einzelner Sprecher, einzelner Stimmabdruck, alle Stimmabdrücke.
IDs werden nie wiederverwendet. Beim Laden wird ein Stimmabdruck ohne Einwilligung abgelehnt.

**Speicherformat:** Eigenes, versioniertes Binärformat (Magic `OFSPKDB`, Version 1), keine neue Bibliothek. Eine
Datenbank gehört zu genau einem Embedding-Modell (`embeddingModelId`), weil Abdrücke verschiedener Modelle nicht
vergleichbar sind. Ablage durch die Plattform im App-Container, vom Backup ausgeschlossen. Fehlerhafte Dateien werden
abgelehnt, nicht repariert.

**Offen:** Segmentierung und Embeddings in den Apps (pyannote, CAM++), Oberfläche für Bestätigung, Einwilligung
und Löschen, Speichern der Datei je Plattform, Modellwechsel (Abdrücke neu aufbauen).

## E-012: Aufnahme in der App mit dem Handy-Mikrofon (2026-12-07)

**Anlass:** Bis ein Plaud-Testgerät da ist, soll man Offscribe trotzdem mit echten Gesprächen nutzen und am Handy
messen können. Die Aufnahme braucht kein Netz und keinen Rekorder.

**Format:** WAV, PCM 16 Bit, mono, 16 kHz, also direkt das Eingangsformat der Spracherkennung (kein Umrechnen beim
Transkribieren, ~1,9 MB pro Minute, 115 MB pro Stunde). Opus wäre kleiner, bräuchte aber auf beiden Plattformen einen
Encoder und beim Transkribieren wieder einen Decoder (Roadmap „Opus → PCM“). Der WAV-Kopf (`Pcm16Wav` im gemeinsamen
Kern) wird alle 5 s und am Ende neu geschrieben; beendet sich die App mitten in der Aufnahme, repariert die Liste den
Kopf beim nächsten Öffnen. Verloren sind dann höchstens die Daten, die noch nicht auf der Platte waren.

**Ablage:** Ein Ordner pro Aufnahme unter `recordings/<id>/` im App-Container (`info.txt`, `audio.wav`,
`transkript.tsv`), Formate und IDs aus `core/recording` (gemeinsam, getestet). Plaud-Aufnahmen kommen später in
denselben Ordner und dieselbe Liste (`RecordingSource`). Das Transkript speichert die Zeiten je Abschnitt, weil die
Sprecher-Zuordnung (E-011) sie braucht. Android: Backups sind für die ganze App aus. iOS: Ordner in Application
Support, vom Backup ausgeschlossen, Dateischutz „bis zum ersten Entsperren“, damit bei gesperrtem Bildschirm
weitergeschrieben werden kann.

**Android:** `AudioRecord` mit Quelle `VOICE_RECOGNITION` (für Spracherkennung gedacht, ohne automatische
Verstärkung), 16 kHz direkt, sonst 48/44,1 kHz mit dem gemeinsamen `Resampler`. Die Aufnahme gehört dem Prozess
(`PhoneRecorder`), ein Foreground-Service vom Typ `microphone` (`RecordingService`) hält sie bei gesperrtem
Bildschirm am Laufen, Mitteilung mit Laufzeit und „Stoppen“. Neue Berechtigungen: `RECORD_AUDIO` (wird beim ersten
Start gefragt), `FOREGROUND_SERVICE_MICROPHONE`. Android erlaubt den Mikrofon-Service nur, wenn die Aufnahme in der
sichtbaren App gestartet wird; Starten aus dem Hintergrund ist bewusst nicht vorgesehen.

**iOS:** `AVAudioEngine` mit Tap am Mikrofon, `AVAudioConverter` auf 16 kHz mono. Audio-Sitzung `.record`,
Hintergrundmodus `audio`, damit die Aufnahme bei gesperrtem Bildschirm weiterläuft. Text für
`NSMicrophoneUsageDescription` sagt, dass Audio und Transkript auf dem iPhone bleiben. Unterbricht ein Anruf die
Aufnahme, wird sie beendet und gespeichert (kein automatisches Fortsetzen). Die Erkennung (`AsrWorker.shared`) teilen
sich Testbildschirm und Aufnahmen, damit das Modell nur einmal im Speicher liegt.

**Danach transkribieren:** Endet eine Aufnahme und ist das Modell installiert, startet die Transkription von selbst,
auf beiden Plattformen mit der Hintergrundverarbeitung aus E-010. Jede Aufnahme lässt sich auch von Hand (neu)
transkribieren oder löschen (mit Rückfrage; löscht Audio und Transkript).

**Datenschutz:** Keine neue Netzwerkberechtigung, kein Teilen-Knopf. „Text kopieren“ legt das Transkript nur in die
lokale Zwischenablage. Mitteilungen zeigen nur Laufzeit bzw. Titel und Fortschritt, nie Text.

**Unbestätigt:** Ob jedes Handy 16 kHz direkt liefert (sonst greift das Umrechnen), wie gut `VOICE_RECOGNITION` bzw.
die iOS-Standardeinstellung in einem Besprechungsraum klingt, und ob AltStore den Hintergrundmodus `audio` mitnimmt.
Das Mikrofon selbst testen weder der Emulator (ohne Audio) noch der iOS-Simulator in der CI; geprüft sind Ablage,
WAV-Kopf, Reparatur und Transkription einer gespeicherten Aufnahme.

## E-013: Sprechertrennung und Stimmabdrücke in den Apps (2026-12-07)

**Entscheidung:** Beide Apps finden die Sprecher einer Aufnahme mit sherpa-onnx, im selben Dekodier-Durchgang wie
die Transkription: pyannote segmentation-3.0 (int8) teilt in Sprecherabschnitte, 3D-Speaker CAM++ zh_en advanced
berechnet die Embeddings, FastClustering (Schwelle 0,8, `min_duration_on` 0,3 s, `min_duration_off` 0,5 s) gruppiert.
Werte und Modelle wie im Benchmark (`bench/offbench/diarize.py`, `docs/benchmark.md`: DER 4,7 %). Das Embedding
eines Sprechers ist wie im Benchmark der nach Dauer gewichtete Mittelwert der normierten Embeddings seiner Abschnitte
ab 0,5 s (`ClusterEmbedding`). Die Sprecher gehen als `VoiceCluster` an `SpeakerDatabase.suggest` (E-011).
Gemeinsam (`commonMain`, `core/speakers/Diarization.kt`): Einstellungen, Cluster-Embedding, Zusammenführen,
Zuordnung der Textabschnitte zu Sprechern (meiste Überlappung), Beschriftung. Je Plattform nur die sherpa-onnx-Aufrufe
(`SpeakerDiarizer`, `LongFormDiarizer` in Kotlin und Swift).

**Lange Aufnahmen:** sherpa-onnx diarisiert ein ganzes Array. Die Apps arbeiten deshalb in Stücken von 10 min
(38 MB Audio) und führen die Sprecher der Stücke zusammen: gleicher Sprecher, wenn der Kosinus die Schwelle aus
`RecognitionPolicy` für die kürzere Sprechdauer erreicht (gleiche Regel wie das Wiedererkennen über Aufnahmen);
zwei Sprecher eines Stücks werden nie zu einem. Das ist nicht im Benchmark gemessen: **unbestätigt**, mit langen
echten Aufnahmen prüfen.

**Modelle in der App:** pyannote (1,5 MB) ist wie Silero VAD immer eingebaut (E-009). CAM++ (28 MB) liegt über der
10-MB-Grenze; der Nutzer hat entschieden (2026-12-07): in die App, aber Entwicklungs-Builds laden es von Hand, damit das
Bauen weniger Ressourcen braucht. Android: nur der Release-Build holt es (Gradle-Task `fetchSpeakerEmbeddingModel`),
Debug-Builds lesen eine per adb kopierte Datei. iOS: `scripts/fetch-speaker-model.sh --ios`, die CI tut das für
Tests und `.ipa`. Prüfsummen dreifach wie bei Silero VAD (`BundledModels`, Gradle, Skripte); die App prüft vor
Benutzung. Die SHA-256-Werte wurden in der CI von der festen HF-Revision gelesen (aus der Cloud-Sandbox ist Hugging Face
gesperrt); Linux- und macOS-Runner ergaben dieselben Werte.

**Datenschutz:** Embeddings einer Aufnahme bleiben im Speicher, bis die Vorschläge berechnet sind. Die Datenbank-Datei
wird bisher nur gelesen (Android `noBackupFilesDir`, iOS Application Support); Schreiben kommt mit der
Bestätigungs-Oberfläche. Messwerte zum Kopieren enthalten nur die Zahl der Sprecher.

**Offen:** Sprecher-Oberfläche (bestätigen, Namen, Einwilligung, Datei speichern), Messung auf echten Handys
(Zeit und Speicher bei 60 min), Schwellen mit echten Plaud-Aufnahmen kalibrieren.

## E-014: Ogg Opus dekodieren: gemeinsamer Demuxer, Decoder der Plattform (2026-12-07)

**Anlass:** Plaud-Aufnahmen sind nach dem Entschlüsseln Ogg Opus (16 kHz, 32 kbit/s, [OP] in `plaud-protokoll.md`).
Android liest Ogg Opus zwar mit `MediaExtractor`, lehnt aber Plaud-Dateien wegen eines zusätzlichen Nicht-Opus-Streams
ab ([OP]). iOS kann Ogg mit `AVAudioFile` gar nicht öffnen. Beides muss vor der Spracherkennung gelöst sein.

**Entscheidung:** Den Ogg-Container liest der gemeinsame Kern (`core/audio/OggOpusDemuxer`, reines Kotlin): Seiten
in beliebigen Stücken, CRC und Seitenfolge des Opus-Streams geprüft, andere Streams übersprungen (auch wenn sie erst
mitten in der Datei beginnen), Pakete über Seitengrenzen zusammengesetzt, Paketdauer aus dem TOC-Byte (RFC 6716).
Eine abgeschnittene Datei (ohne Endseite) wird bis zum letzten vollständigen Paket gelesen; die strenge Prüfung von
Plaud-Downloads bleibt Aufgabe von `OggValidator`. Dekodiert wird mit dem Opus-Decoder der
Plattform: Android `MediaCodec` (`audio/opus`, seit Android 5 im System), iOS `AVAudioConverter` mit
`kAudioFormatOpus` (seit iOS 11). Pre-Skip am Anfang und Füllung am Ende schneidet `OpusTrimmer` (RFC 7845,
Abschnitt 4) für beide gleich; den Decodern wird Pre-Skip 0 gegeben, damit nichts doppelt abgeschnitten wird.
Danach geht es wie bei jeder anderen Datei weiter: Android liefert 48 kHz mono an `LongFormTranscriber` (der umrechnet),
iOS rechnet mit einem zweiten `AVAudioConverter` auf 16 kHz mono um.

**Verworfen:** Eine eigene Opus-Bibliothek (libopus als native Bibliothek oder Java-Port) in der App: mehr Code
und Build-Aufwand für etwas, das beide Systeme schon mitbringen. Den Plaud-Zusatz-Stream vor dem Dekodieren
herausschneiden und dann `MediaExtractor` nehmen: löst iOS nicht.

**Einbindung:** `AudioDecoder` (Android) und `AudioFileReader` (iOS) erkennen Ogg am Dateianfang `OggS`. Ogg ohne
Opus (z. B. Vorbis) geht wie bisher an `MediaExtractor` bzw. `AVAudioFile`; Android versucht `MediaExtractor` auch,
wenn der Demuxer eine Opus-Datei ablehnt, bevor Audio geliefert wurde (z. B. Surround). Der Testbildschirm nimmt damit
Ogg-Opus-Dateien an (Dateiauswahl um `ogg`/`opus` ergänzt); später laufen Plaud-Aufnahmen denselben Weg.

**Geprüft:** Kern-Tests mit synthetischen Ogg-Seiten (Fortsetzungspakete, Trimmen, Fehlerfälle) und mit echten
libopus-Dateien aus `testdata/opus/` (Töne, erzeugt mit `scripts/make-opus-testdata.py`, eine Variante mit
Plaud-artigem Zusatz-Stream). Dieselben Dateien dekodieren die Geräte-Tests auf dem Android-Emulator und im
iOS-Simulator (Länge, Frequenzen, gleiches Ergebnis mit und ohne Zusatz-Stream).

**Unbestätigt:** Ob echte Plaud-Dateien genau so aufgebaut sind wie unsere Nachbildung (Zusatz-Stream, 20-ms-Pakete);
das zeigt erst das Testgerät. Mono und Stereo werden unterstützt (Stereo wird gemischt), mehr als 2 Kanäle
(Mapping-Familie 1) abgelehnt; wie viele Kanäle Plaud-Dateien haben, ist offen (Feld im Header, siehe
„Am eigenen Gerät zu prüfen“ in `plaud-protokoll.md`). Ob Apples Opus-Decoder ohne „Magic Cookie“ selbst
Vorlauf-Samples verwirft, ist nicht dokumentiert; der iOS-Test prüft die Länge deshalb auf ±100 Samples.

## E-015: Sprecher in der App benennen, Einwilligung und Löschen (2026-12-07)

**Entscheidung:** Aufnahmen aus der Liste (E-012) werden jetzt mit Sprechererkennung transkribiert (E-013). Die
Sprecher einer Aufnahme liegen neben dem Transkript in `sprecher.tsv` (`RecordingSpeakersCodec`, gemeinsamer Kern):
Kürzel (`S1`, `S2`, …), Sprechdauer, bestätigte Person (ID aus der Sprecher-Datenbank), Cluster-Embedding und die
Sprecherabschnitte. Vorschläge werden beim Anzeigen gegen die aktuelle Datenbank berechnet (`SpeakerReview`), nicht
beim Transkribieren; wer später in einer anderen Aufnahme benannt wird, wird so auch in älteren Aufnahmen
vorgeschlagen. Die Logik (Vorschläge, Beschriftung, Entscheidungen) steckt in `SpeakerReview` und
`SpeakerAssignment` in `commonMain` und ist unter Linux getestet; die Apps laden und speichern nur die Dateien.

**Oberfläche:** Im aufgeklappten Transkript steht vor jedem Abschnitt der Name bzw. `S1 (Anna?)` für einen Vorschlag.
Darunter je Sprecher: Sprechdauer, Status, „Bestätigen“ (Vorschlag übernehmen) und „Benennen“/„Ändern“ (bekannte
Person wählen oder neue anlegen, optional mit Einwilligung). Ein neuer Startbildschirm-Eintrag „Sprecher“ listet die
Personen: umbenennen, Einwilligung eintragen oder widerrufen, Stimmabdruck löschen, Person löschen, alle Stimmdaten
löschen. „Kopieren“ übernimmt die Namen. Die Navigation hat nur diesen einen neuen Eintrag.

**Embedding nur bis zur Entscheidung:** Mit der ersten Entscheidung über einen Sprecher verlässt sein Embedding die
Aufnahme: mit Einwilligung (und ab 2 s Sprache) geht es in den Stimmabdruck der Person, sonst wird es verworfen. Eine
Aufnahme hält also nie einen biometrischen Vektor einer benannten Person, und ein Sprecher kann nicht zweimal gelernt
werden. Folge: Wird eine Zuordnung geändert, ändert sich nur der Name; ein falsch gelernter Abdruck wird unter
„Sprecher“ gelöscht und baut sich mit den nächsten Bestätigungen neu auf. Unentschiedene Sprecher behalten ihr
Embedding, solange die Aufnahme existiert (das Audio liegt ohnehin daneben); „Alle Stimmdaten löschen“ entfernt auch
diese. Eine Person ist höchstens ein Sprecher pro Aufnahme (Vorschläge schließen bestätigte Personen aus; wird eine
Person einem zweiten Sprecher zugeordnet, verliert der erste die Zuordnung).

**Einwilligung (DSGVO Art. 9):** Beim Anlegen einer Person ist die Einwilligung ein eigenes Häkchen mit Vermerk, wie
sie gegeben wurde; ohne sie wird nur der Name verwendet. Widerruf löscht den Stimmabdruck sofort (E-011). Wird eine
Person gelöscht, steht in ihren Transkripten wieder das Kürzel (IDs werden nie wiederverwendet).

**Speichern:** Datenbank und Aufnahmedatei werden unter einer Sperre geändert und atomar geschrieben (erst die
Aufnahmedatei, dann die Datenbank: schlägt die Datenbank fehl, fehlt höchstens ein Lernschritt, nie doppelt).
Eine unlesbare Datenbank wird nicht überschrieben; die Apps zeigen dann keine Namen und bieten nur „Alle Stimmdaten
löschen“ an. Das löscht die Datenbank und, weil eine neue ihre IDs wieder ab 1 vergibt, auch alle Zuordnungen in den
Aufnahmen; unlesbare Sprecherdateien werden ebenfalls gelöscht. Neu transkribieren übernimmt die Entscheidungen:
jeder neue Sprecher erbt die Zuordnung des bisherigen Sprechers, mit dem er sich zeitlich am meisten überschneidet,
und ein schon gelernter Sprecher bekommt kein Embedding zurück (`carryOver`). Findet der neue Durchgang keine
Sprecher (z. B. Modell fehlt), bleibt die alte Datei. Der Dialog „Wer ist S1?“ wählt nie von sich aus eine beliebige
Person vor, nur die bisherige Zuordnung, den Vorschlag oder „Neue Person“.

Wechselt später das Embedding-Modell, entsteht eine neue Datenbank-Datei mit IDs ab 1: dann müssen die Zuordnungen
in den Aufnahmen ebenfalls zurückgesetzt werden (offen, gehört zum Modellwechsel aus E-011).

**Unbestätigt:** Bedienung und Wartezeit am echten Handy; die zusätzliche Zeit der Sprechererkennung bei langen
Aufnahmen (E-013, Messung offen). Fehlt das Sprechermodell (Android-Debug ohne `adb push`), wird ohne Sprecher
transkribiert, und die Liste nennt den Grund.

## E-016: Plaud-Einrichtung mit Login in der App, Transfer mit Fortsetzen (2026-12-08)

**Anlass:** E-002 ließ offen, wie Signatur (`sn-sign`) und Schlüsselpaar (`gen_key`) aufs Handy kommen. Der Nutzer hat
am 2026-12-08 entschieden: **Plaud-Login direkt in der App** (statt Skript am PC und Datei-Import). Damit löst diese
Entscheidung die Regel „Android ohne `INTERNET`“ aus E-002 und CLAUDE.md (harte Regel 1) für genau diesen Zweck ab.

**Netz nur für die Einrichtung:** Die Android-App bekommt `INTERNET`. Netzwerkcode gibt es an genau einer Stelle je
Plattform (`PlaudKeySetupRunner`), er schickt nur, was der gemeinsame Zustandsautomat `PlaudKeySetup` vorgibt: zwei
POST-Anfragen an `*.plaud.ai` über HTTPS, keine Umleitungen außer der Regions-Umleitung im JSON (ebenfalls nur
`*.plaud.ai`). Audio, Transkripte, Stimmabdrücke und Aufnahme-Metadaten werden nie übertragen. Die Anmeldung läuft
in einer Webansicht auf Plauds eigener Seite `web.plaud.ai`; die App liest danach nur das Cookie `pld_ut`
(Nutzer-Token) und löscht Cookies und Seitendaten wieder (iOS: nicht dauerhafter Datenspeicher). Die Webansicht
bleibt auf plaud.ai und den Anmelde-Anbietern, die Plaud verlinkt (Google, Apple; Google lehnt eingebettete
Ansichten oft ab, E-Mail-Login geht). Ablauf, Header, Fernet-Hülle und Regions-Umleitung nach [PA]
(`PlaudAPI.swift`, `plaud_cloud_pull.py`); der Fernet-Schlüssel ist app-weit und dort veröffentlicht, kein
Nutzergeheimnis.

**Schlüsselpaar nur einmal:** `gen_key` wird nur beim ersten Einrichten (oder nach Kontowechsel) aufgerufen, weil
unbekannt ist, ob es jedes Mal ein neues Paar liefert. Für jeden weiteren Rekorder wird nur die Signatur geholt.

**Ablage:** `plaud/konto.txt` (`PlaudAccountCodec`: Bind-Token, öffentlicher Schlüssel, Signatur je Seriennummer),
vom Backup ausgeschlossen. Der private Schlüssel: iOS im Schlüsselbund (PKCS#1, „nach erstem Entsperren, nur dieses
Gerät“), Android verschlüsselt mit einem AES-256-GCM-Schlüssel aus dem Android-Keystore (`PlaudSecrets`). Ein
RSA-Schlüssel lässt sich in den Android-Keystore nur mit Zertifikatskette importieren, deshalb wird er verpackt statt
importiert; im Speicher liegt er nur, solange ein Rekorder entsperrt oder eine Aufnahme entschlüsselt wird.
„Plaud-Zugang löschen“ entfernt alles davon.

**Krypto für die Einrichtung:** SHA-256, HMAC-SHA256 und AES-128-CBC (für Fernet) in reinem Kotlin wie E-004, gegen
FIPS-180-4-, RFC-4231-, FIPS-197- und Fernet-Spec-Vektoren und die JDK geprüft. Nur für die Antworten von Plaud,
nie für Nutzerdaten. Dazu ein kleiner JSON-Leser (`core/json`), keine neue Bibliothek.

**Transfer:** `PlaudSync` lädt fehlende Aufnahmen (älteste zuerst) in `recordings/<id>/plaud.bin.part` und setzt
nach einem Abbruch an deren Länge fort (Befehl 28 mit Startoffset). Ein Fehler beendet den Lauf, die Verbindung
wird getrennt und beim nächsten Mal neu aufgebaut, weil der Rekorder sonst noch Pakete des abgebrochenen Transfers
schicken kann. [PA] stoppt einen laufenden Transfer stattdessen mit Befehl 29 als Anfrage; das ist nach harter
Regel 2 nicht freigegeben. Fertige Dateien heißen `plaud.bin` und **bleiben erhalten** (das Original, ~14 MB pro
Stunde); `PlaudAudioConverter` schreibt daneben die geprüfte `audio.ogg`, die dann wie jede Ogg-Datei
transkribiert wird (E-014). Schlägt die Prüfung fehl, gibt es keine `audio.ogg`, das Original bleibt, und die
Liste zeigt „nicht entschlüsselt“. Der Prüfwert aus Befehl 29 wird in `plaud-pruefwert.txt` abgelegt, bis sein
Algorithmus bekannt ist. `info.txt` bekommt `plaud-geraet` und `plaud-sitzung`, damit eine Aufnahme wiedergefunden
wird.

**Swift und Koroutinen:** Swift kann Kotlin-`suspend`-Funktionen nicht implementieren. Für iOS gibt es deshalb im
gemeinsamen Kern `CallbackPlaudLink` (CoreBluetooth reicht Pakete herein und bekommt Schreibaufträge mit
Rückruf), `BlockingPlaudTransferStore` und `PlaudDownloader`; alles unter Linux gegen den Simulator getestet.

**Bildschirm „Plaud-Rekorder“** (beide Apps): suchen, einmalig einrichten, verbinden, Liste mit Status (neu,
teilweise, auf dem Handy), „Neue Aufnahmen laden“, danach entschlüsseln und transkribieren (eine Transkription
zur Zeit, die übrigen warten in der Aufnahmeliste). Nur Protokoll 20 wird angeboten.

**Laden im Hintergrund (Android, 2026-12-08):** Die Arbeit liegt im prozessweiten `PlaudController`; der
Foreground-Service `PlaudTransferService` (Typ `connectedDevice`, Wake-Lock bis 4 h) hält den Prozess, solange
geladen wird, mit Fortschritt und „Abbrechen“ in der Benachrichtigung. Verlässt der Nutzer den Bildschirm ohne
laufenden Download, wird die Bluetooth-Verbindung geschlossen. Fertig geladene Aufnahmen transkribiert die App nur
sofort, wenn sie sichtbar ist (aus dem Hintergrund darf Android den Transkriptions-Service nicht starten); sonst
warten sie in der Aufnahmeliste. iOS: Laden im Hintergrund (`bluetooth-central`) ist offen.

**Unbestätigt:** Alles am echten Rekorder: Login-Seite und Cookie, Antworten von `sn-sign`/`gen_key`, Durchsatz,
Fortsetzen nach echtem Verbindungsabbruch, ob der Rekorder während einer Aufnahme wirklich den Handshake ablehnt
(Status 2, dann wächst keine Aufnahme während des Ladens).

## E-017: App-Sperre mit Biometrie oder Gerätecode (2026-12-08)

**Kontext:** Aufnahmen, Transkripte und Stimmabdrücke liegen nur auf dem Handy (harte Regel 1). Wer das
entsperrte Handy in der Hand hat, sieht sie trotzdem. Stimmabdrücke sind biometrische Daten (Art. 9 DSGVO).
Auswahl des Nutzers in Phase 5 der Roadmap.

**Entscheidung:**
- Standardmäßig an, abschaltbar auf dem Startbildschirm. Ohne Displaysperre/Gerätecode greift sie nicht (das
  System könnte nicht prüfen); der Schalter sagt das.
- Gesperrt nach einem echten Wechsel in den Hintergrund (Android `onStop`, iOS Szenenphase `background`).
  Verzögerung wählbar: Sofort (Standard), nach 1 Minute, nach 5 Minuten (`AppLockDelay`, Nutzer 2026-12-08).
  Eine zurückgestellte Uhr sperrt sofort; ein Kaltstart sperrt immer. Systemdialoge über der App (Berechtigungen, Bluetooth einschalten, die eigene Abfrage) zählen
  nicht. Android: die eigenen Dateiauswahl-Dialoge (Modell-Import, Audio wählen) sperren auch nicht
  (`AppLockGate.expectExternalActivity`), sonst ginge das Ergebnis verloren.
- Prüfung durch das System: Android `BiometricPrompt` mit `BIOMETRIC_STRONG` oder Gerätecode, iOS
  `LAContext.deviceOwnerAuthentication` (Face ID/Touch ID, Gerätecode als Ausweichweg). Die App speichert nichts
  Biometrisches.
- Im App-Umschalter verdeckt: Android 13+ `setRecentsScreenshotEnabled(false)`, Android 12 `FLAG_SECURE` (sperrt dort
  auch Screenshots in der App); iOS deckt ab, sobald die Szene nicht aktiv ist.
- Gesperrt ist die App nicht bedienbar: Android nimmt die Oberfläche aus der Komposition (gespeicherter Zustand
  bleibt), iOS deckt sie ab und schaltet sie inaktiv. Der Schalter lässt sich nur entsperrt ändern.
  Einschalten erst nach einer erfolgreichen Systemprüfung (Face ID/Fingerabdruck/Gerätecode), damit sich niemand mit
  einer nicht funktionierenden Displaysperre aussperrt; Ausschalten ohne Prüfung (nur entsperrt erreichbar).
  Android lässt die App unter der Sperre bewusst nicht geladen: sonst müssten Touch und Tastatur darunter eigens
  blockiert werden.
- Logik als reiner Zustandsautomat im Kern (`core/security/AppLock`, Tests in `commonTest`).
- Dateischutz: Die Sperre ist eine Bedienschranke, keine Verschlüsselung. Die Dateien bleiben in der
  Standard-Schutzklasse (iOS „bis zur ersten Entsperrung“, Android geräteverschlüsselter Speicher nach erster
  Entsperrung), weil Aufnahme, Download und Transkription bei gesperrtem Bildschirm weiterlaufen müssen. Eine
  strengere Klasse (`complete`) würde das abbrechen.

**Unbestätigt:** Verhalten am echten Gerät (Face ID im AltStore-Build, Gerätecode-Bildschirm auf Android als
eigene Activity, App-Umschalter-Vorschau).

## E-018: Export und Teilen nur über das Teilen-Menü, auf ausdrücklichen Tipp (2026-12-08)

**Kontext:** Harte Regel 1 sagt, dass Audio, Transkripte und Stimmabdrücke das Handy nie verlassen. Im Alltag
braucht der Nutzer Transkripte trotzdem woanders (Protokoll, Untertitel, Weitergabe). Auswahl des Nutzers auf der
Entscheidungskarte in Phase 5: „Teilen-Menü auf ausdrücklichen Tipp“ (statt „Nur als Datei speichern“ oder
„Kein Export“).

**Entscheidung:**
- Daten verlassen Offscribe nur, wenn der Nutzer bei einer Aufnahme ausdrücklich auf „Teilen“ tippt und ein
  Format wählt. Dann öffnet sich das Teilen-Menü des Systems (Android `ACTION_SEND`, iOS
  `UIActivityViewController`/`ShareLink`). Wohin die Datei geht, wählt der Nutzer dort.
- Offscribe selbst baut dafür keine Netzwerkverbindung auf. Es gibt keinen automatischen Export, keinen Export im
  Hintergrund, keinen Sammel-Export aller Aufnahmen und kein eingebautes Cloud-Ziel. Regel 1 gilt für alles andere
  unverändert, auch für Analytics, Crash-Reports und Backups.
- Formate: Text (`.txt`, mit Zeitmarken und Sprechernamen), Untertitel (`.srt`, `.vtt`) aus dem Kern
  (`core/export`), PDF je Plattform (Android `PdfDocument`, iOS `UIPrintPageRenderer` mit
  `UISimpleTextPrintFormatter`, der lange Texte auf Seiten verteilt) und das Audio, wie es
  gespeichert ist (Telefon `audio.wav`, Plaud `audio.ogg`).
- Stimmabdrücke (Embeddings), die Sprecher-Datenbank, `sprecher.tsv` und das Plaud-Original `plaud.bin` werden nie
  exportiert. Sprechernamen stehen nur als Beschriftung im Text.
- Die Exportdatei entsteht in einem eigenen Cache-Ordner (`export/`). Beim App-Start werden Exporte gelöscht, die
  älter als ein Tag sind, beim nächsten Export die, die älter als eine Stunde sind (Ziel-Apps wie Mail-Entwürfe
  lesen die Datei manchmal erst später). Android gibt sie über einen `FileProvider` nur der gewählten App frei (Leserecht, kein Pfad nach außen).
- Vor dem ersten Teilen steht im Format-Dialog, dass die Datei Offscribe verlässt und die Ziel-App sie behalten
  kann.

**Unbestätigt:** Ob andere Apps das Plaud-Ogg (Opus mit Zusatzstrom, siehe E-014) abspielen; Verhalten des
Teilen-Menüs am echten Gerät.

## E-019: Navigation mit drei Reitern, eigene Ansicht pro Aufnahme (2026-12-08)

**Kontext:** Der Startbildschirm war eine Liste gleichrangiger Knöpfe (Aufnahmen, Plaud, Sprecher, Test, Diagnose)
mit dem Schalter der App-Sperre. In der Aufnahmeliste klappte jede Karte mit ganzem Transkript, Sprechern und bis zu
fünf Knöpfen auf. Der Nutzer hat am 2026-12-08 die UI/UX-Überarbeitung angestoßen und alle Vorschläge freigegeben.

**Entscheidung:**
- Beide Apps haben unten drei Reiter: **Aufnahmen** (Start), **Sprecher**, **Einstellungen**. App-Sperre,
  Plaud-Rekorder, Sprachmodell (früher „Transkription testen“) und Gerätediagnose liegen unter Einstellungen,
  dazu ein Datenschutz-Hinweis und die Version. „Plaud“ steht zusätzlich oben in der Aufnahmeliste.
- Die Aufnahmeliste zeigt je Aufnahme nur Titel, Datum, Dauer, Quelle, Status und zwei Zeilen Vorschau. Antippen
  öffnet die Aufnahme als eigene Ansicht: Abspielen und Mitlesen, Sprecher (als Blatt), Teilen und ein Menü mit
  Titel ändern, Text korrigieren, Text kopieren, (Neu) transkribieren und Löschen.
- Aufnehmen startet über einen festen Knopf (Android schwebender Knopf, iOS Leiste unten). Eine laufende Aufnahme
  bleibt mit Zeit, Pegel und Stopp unten sichtbar, auch beim Suchen.
- Android: echte Titelleisten mit Zurück-Pfeil (Material 3), Zurück auf einem anderen Reiter führt zu den
  Aufnahmen. Keine Navigationsbibliothek: drei Reiter und eine Ebene darüber reichen. Icons als eigene
  Vektorpfade (`ui/AppIcons.kt`) statt der Material-Icons-Bibliothek.
- Deeplinks bleiben: `offscribe://modell-import` öffnet Einstellungen → Sprachmodell, die Plaud-Mitteilung
  Einstellungen → Plaud-Rekorder.

**Unbestätigt:** Bedienung am echten Gerät (Android und iPhone).

**Nachtrag 2026-12-11 (Nutzer):** Der Plaud-Rekorder ist ein eigener, vierter Reiter **Rekorder** (zwischen Aufnahmen
und Sprecher), nicht mehr unter Einstellungen. Grund: iOS öffnete ihn im Reiter Einstellungen, Zurück landete deshalb
dort, auch wenn man aus der Aufnahmeliste kam. Der Knopf „Plaud“ oben in der Aufnahmeliste entfällt; „Plaud verbinden“
im leeren Zustand und die Plaud-Mitteilung wechseln zum Reiter Rekorder.

## E-020: LiteRT-LM als Runtime für Zusammenfassungen mit lokalem LLM (2026-12-08)

**Kontext:** Transkripte sollen später auf dem Handy aufbereitet und zusammengefasst werden. Angesehen wurden
google-ai-edge/gallery (Apache 2.0, LiteRT-LM, `.litertlm`) und a-ghorbani/pocketpal-ai (MIT, llama.cpp über
`llama.rn`, GGUF). Laut PocketPals Messungen (`src/store/bundledDeviceRules/rules.{ios,android}.json`) erreicht
Gemma 4 E2B mit llama.cpp auf iPhones der Stufe „high“ etwa 33 Token/s, auf Android nur 7–9 Token/s (CPU).

**Entscheidung (Nutzer, 2026-12-08):**
- Runtime ist **LiteRT-LM** (google-ai-edge/LiteRT-LM, Apache 2.0) auf beiden Plattformen: Android über
  `com.google.ai.edge.litertlm:litertlm-android` (GPU/CPU), iOS über das Swift-Paket oder die C-API. Die Kotlin-API
  gibt es auch für die JVM (`litertlm-jvm`), damit Logik unter Linux testbar bleibt.
- llama.cpp bleibt nur Ausweichweg, falls die iOS-Variante (Swift-API laut README „Early Preview“) nicht trägt.
- Startmodell ist Gemma 4 E2B-it (`litert-community/gemma-4-E2B-it-litert-lm`, Apache 2.0, nicht gated,
  2,6 GB, laut Gallery-Modellliste ab 8 GB RAM). Endgültige Modellwahl nach dem Vergleich in `bench/`.
- Modelle kommen wie die ASR-Modelle über die Download-Seite und den Import (E-007), mit fester Revision und SHA-256.
  Kein Netzwerkcode in der App, Regel 1 gilt unverändert. Firebase, HF-Login und eingebauter Download aus den beiden
  Vorbild-Apps werden nicht übernommen.
- Lange Transkripte werden abschnittsweise zusammengefasst (erst je Abschnitt, dann gesamt), nicht in einem Kontext.

**Unbestätigt:** Geschwindigkeit und Speicher von LiteRT-LM auf unseren Handys, Reife der iOS-Variante,
Qualität deutscher Zusammenfassungen kleiner Modelle.

## E-021: Audiodateien importieren, als 16-kHz-WAV wie eine Handy-Aufnahme (2026-12-08)

**Kontext:** Der Nutzer hat bemerkt, dass es nur „Aufnehmen“ gibt und keinen Weg, vorhandene Audiodateien
(z. B. eine Sitzung, die jemand anderes aufgenommen hat) in Offscribe zu transkribieren (Nutzer, 2026-12-08).

**Entscheidung:**
- Zwei Wege hinein, beide nur auf Handlung des Nutzers: die Dateiauswahl des Systems über den Knopf „Importieren“
  neben „Aufnehmen“ (Android `ACTION_OPEN_DOCUMENT` mit `audio/*` und `application/ogg`, mehrere Dateien;
  iOS `fileImporter` mit `public.audio`) und „Teilen“ bzw. „Öffnen mit“ aus einer anderen App (Android
  `ACTION_SEND`/`SEND_MULTIPLE`/`VIEW` mit `content://`, iOS `CFBundleDocumentTypes` für `public.audio` mit
  `LSSupportsOpeningDocumentsInPlace`). Ogg und Opus sind auf iOS zusätzlich als Audio-Typen deklariert.
- Die Datei wird beim Import mit dem Decoder dekodiert, den die Transkription schon nutzt (Android `AudioDecoder`,
  iOS `AudioFileReader`), und als `audio.wav` (16 kHz, mono, 16 bit) abgelegt. Danach ist sie eine Aufnahme wie
  eine vom Handy: Abspielen, Wellenform, Transkription, Sprecher, Suche und Export laufen ohne Sonderfall.
  Das Original wird nicht behalten (Speicher; für Sprache reichen 16 kHz). Quelle in `info.txt`: `quelle=import`
  (`RecordingSource.IMPORTED`), Titel aus dem Dateinamen (`AudioImport.title`), Beginn = Zeitpunkt des Imports.
- Der Ordner der Aufnahme entsteht zuerst in einem temporären Ordner und wird am Ende in einem Schritt zu den
  Aufnahmen verschoben. Ein abgebrochener Import hinterlässt keine halbe Aufnahme; Reste löscht der App-Start.
  Android kopiert die Datei vorher in den Cache, weil die Leseberechtigung einer geteilten Datei enden kann.
- Vor dem Import prüft `StorageCheck.beforeImport` den Platz (WAV-Größe aus der Dauer plus Reserve), währenddessen
  bricht der Import vor der Reserve ab.
- Nach dem Import wird automatisch transkribiert, wenn das Modell da ist. Läuft schon eine Transkription, wartet
  die Datei in einer Warteschlange im Speicher; „Abbrechen“ bei der Transkription leert sie.
- Harte Regel 1 bleibt unberührt: Daten kommen nur herein, Offscribe öffnet keine Verbindung. iOS-Kopien in
  `Documents/Inbox` (würden in iCloud-Backups landen) werden nach dem Lesen gelöscht, ältere beim App-Start.

**Unbestätigt:** Verhalten am Gerät (Teilen aus WhatsApp, Sprachmemos, Dateien; ob iOS Ogg/Opus im Picker anbietet;
Dauer des Imports bei einer Stunde MP3).

## E-022: Mehrere Sprachmodelle zur Auswahl, Cohere Transcribe 2 Nano, sherpa-onnx 1.13.4 (2026-12-08)

**Anlass:** Der Nutzer war mit den Transkripten nicht zufrieden und wollte andere Modelle ausprobieren (2026-12-08).
Das erste Benchmark-Set war vorgelesene Sprache nah am Mikrofon; Besprechungen mit dem Rekorder auf dem Tisch haben
Nachhall, Nebengeräusche und freie Rede.

**Messung:** Zweites Testset (VoxPopuli und FLEURS mit synthetischem Raum) und neun Modelle, `docs/benchmark.md`,
Abschnitt „Zweite Runde“. Cohere Transcribe 2 Nano (450 M, 4 Bit, 480 MB, Apache-2.0) hat 8,0 % statt 13,0 % WER
(FastConformer), im Raum 7,3 % statt 15,4 %, auf dem ersten Set 4,2 % statt 4,6 %, long-form 5,8 % statt 6,0 %;
RTF 0,076 statt 0,028 auf 4 x86-Kernen. Whisper turbo Deutsch, Canary-1B-v2, Qwen3-ASR und Parakeet v3 sind schlechter.

**Entscheidung:**
- Die App kennt mehrere Modelle (`AsrModelSpec.ALL`), jedes mit eigenen Prüfsummen als Vertrauensanker und eigenem
  Ordner `models/<id>`. Zwei Modelle: FastConformer DE (Standard, klein und schnell) und Cohere Transcribe 2 Nano
  (empfohlen bei Hall, Nebengeräuschen, freier Rede). Ein Modell ist gewählt (Android `SharedPreferences`,
  iOS `UserDefaults`), es transkribiert alles Neue. Andere bleiben installiert, bis der Nutzer sie löscht.
  Vorhandene Transkripte bleiben unverändert, bis „Neu transkribieren“.
- Auswahl, Import und Löschen unter Einstellungen → Sprachmodell. Der Import erkennt das Modell am Namen der ZIP
  (`<id>-v<n>.zip`) oder der Dateien (`AsrModelSpec.forImportName`) und stellt auf dieses Modell um.
  „Modell herunterladen“ öffnet die Download-Seite am Anker `#<id>`.
- Weg aufs Handy wie E-007: Release-ZIP in `maxx1337/offscribe-models` (`models/<id>.json`), Download im Browser,
  Import mit Prüfung. Kein Netzwerkcode, harte Regel 1 unverändert.
- Kontext um VAD-Abschnitte je Modell (`AsrModelSpec.paddingSeconds`): beide Modelle ±0,3 s (Cohere 6,9 % → 5,8 %).
  Whisper turbo würde 0 brauchen; das Feld bleibt deshalb je Modell.
- **sherpa-onnx 1.12.21 → 1.13.4** auf beiden Plattformen, weil 1.12.21 kein `cohere_transcribe` kennt. 1.13.4 ist die
  neueste Version, die der Maintainer für iOS **und** Android auf Hugging Face spiegelt, jetzt im Repo
  `csukuangfj2/sherpa-onnx-libs` (Commit `211ea017`; AAR SHA-256 `3ac40d94…33eeea`, iOS-Archiv `e0360289…3b9b783199`,
  onnxruntime 1.27.0 auf iOS). FastConformer liefert mit 1.13.4 (Python) für den Testsatz denselben Text; auf
  20 FLEURS-Sätzen gegenüber 2.0.3 nur kleine Abweichungen (Leerzeichen am Anfang, vereinzelt ein Punkt oder Buchstabe).
- Geräte-Tests in der CI (Android-Emulator, iOS-Simulator) laden beide Modelle und transkribieren den Testsatz mit
  Cohere, weil nur so sichtbar wird, ob die mobile onnxruntime den 4-Bit-Operator `MatMulNBits` kann.

**Einschränkungen:** Die 4-Bit-Gewichte von Cohere Nano kommen von Dritten (whisperian/melser, angeordnet von Sporer,
laut NOTICE ohne Änderung der Gewichte), nicht von Cohere selbst; gemessen und eingebaut ist genau dieser Export.
Ein ONNX-Modell führt keinen Code aus; das Risiko ist ein schlechteres Ergebnis, nicht ein Datenabfluss.
Am Handy unbestätigt: Zeit und Speicher (geschätzt RTF ~0,2 auf dem iPhone 14, wenn das Verhältnis zu FastConformer
gleich bleibt), Verhalten mit echten Plaud-Aufnahmen.

**Verworfen:** Whisper turbo Deutsch (1 GB, ~4× langsamer als Nano, schreibt „ss“ statt „ß“), Cohere Transcribe 03-2026
(2,9 GB, 3,9 GB Speicher), Modelldownload in der App (E-007).

## E-023: Zu viele Sprecher: ähnliche Stimmen zusammenlegen, Sprecherzahl wählbar (2026-12-09)

**Anlass:** Erste Messung am iPhone 14 (Nutzer, 2026-12-09): 6 min Besprechung mit 4 Personen, die App fand 7 Sprecher.
Die Cluster-Schwelle 0,8 (E-013) stammt von sauberen synthetischen Meetings.

**Messung:** `bench/offbench/diarize_room.py`, `docs/benchmark.md` Abschnitt „Zu viele Sprecher im Raum“. Die 14
synthetischen Meetings mit Raum (jeder Sprecher an eigener Stelle, Nachhall 0,5 s, Rauschen und Gemurmel bei 15 dB):
bei Schwelle 0,8 zusammen 12 Sprecher zu viel, DER 16,0 %. Das Problem lässt sich also nachstellen. Nachträglich
Cluster mit ähnlichem Embedding zusammenlegen hilft dort (fest 0,6: 12 → 5 zu viel, DER 11,4 %), legt aber in echten
Telefonaten (CallHome, 8 Gespräche) bei 6 von 8 die beiden Personen zusammen (DER 19,4 → 27,4 %).

**Entscheidung:**
- Automatisch: Nach dem Clustern werden Sprecher einer Aufnahme zusammengelegt, wenn ihre Embeddings die Schwelle von
  `RecognitionPolicy` für den kürzeren der beiden erreichen, ähnlichstes Paar zuerst (`RecordingSpeakers.result`).
  Das ist dieselbe Regel, die schon zwischen den 10-min-Stücken galt, jetzt auch innerhalb eines Stücks. Raum: 12 → 9
  zu viel, DER 16,0 → 15,1 %; saubere Meetings und CallHome nicht schlechter. Keine neue Schwelle, nichts auf den
  Testdaten eingestellt.
- Von Hand, in der Sprecher-Ansicht einer Aufnahme: „Zu viele?“ fragt, wie viele Personen sprechen, und legt die
  ähnlichsten Stimmen zusammen, bis es so viele sind (`RecordingSpeakerData.reducedTo`). Im Dialog „Wer ist S3?“
  legt „dieselbe Stimme wie S1“ zwei Sprecher zusammen (`merged`). Beides arbeitet nur mit `sprecher.tsv` (Zeiten und
  Embeddings), ohne das Audio neu zu analysieren, und ist sofort fertig. „Neu transkribieren“ stellt die automatische
  Erkennung wieder her.
- Regeln beim Zusammenlegen: Zwei verschiedene bestätigte Personen werden nie zusammengelegt. Ist einer der beiden
  schon bestätigt, behält der neue Sprecher die Person und hat kein Embedding (eine Stimme lernt nie zweimal, E-015).
  Zwei offene Sprecher: Embedding als nach Sprechdauer gewichteter Mittelwert. Sprecher ohne Embedding (zu kurz) gehen
  an den zeitlich nächsten Sprecher.

**Einschränkungen:** Der synthetische Raum hat je Sprecher eine andere Original-Aufnahme (Hörbuch), echte Besprechungen
nur ein Mikrofon; deshalb trennen die Embeddings dort vermutlich schlechter, wie CallHome zeigt. Eine bessere
automatische Regel braucht echte, beschriftete Raumaufnahmen. Am Gerät unbestätigt.


## E-024: Aufnahme am Rekorder steuern (Start, Pause, Stopp) wird erlaubt (2026-12-09)

**Kontext:** Die Plaud-App erkennt, wenn am Rekorder eine Aufnahme startet, und kann sie pausieren und beenden.
Offscribe sendet bisher nur lesende Befehle (Regel 2 in `CLAUDE.md`: Handshake 1, Liste 26, Download 28).

**Entscheidung (Nutzer, 2026-12-09):** Offscribe darf Aufnahmen am Rekorder starten, pausieren und beenden. Nur das:
Löschen, Reset, Binden, Firmware und Geräteeinstellungen (Rauschunterdrückung, Aufnahmemodus) bleiben verboten.
Die Befehle kommen erst in `PlaudPackets` (eigene, kleine Erlaubnisliste), wenn ihr Format belegt ist: laut
Firmware-Analyse ([PD], `firmware-research/USB-WIFI-RE-20261020.md`) heißen 20–23 „Aufnahmesteuerung“, Nutzdaten
unbekannt. Quelle soll ein Bluetooth-Mitschnitt der Plaud-App am eigenen Rekorder sein. Nicht nach Vermutung bauen.

**Folgen:** Regel 2 in `CLAUDE.md` wird beim Einbau entsprechend ergänzt. Bis dahin nur lesend: Liste aktualisieren,
Statusmeldungen des Rekorders protokollieren.

## E-025: Automatisch übertragen: in Reichweite verbinden, verbunden bleiben, neue Aufnahmen laden (2026-12-10)

**Kontext:** Bisher muss man auf dem Plaud-Bildschirm jedes Mal suchen und „Verbinden“ tippen (Nutzer, 2026-12-10).
Die Plaud-App bietet „Autom. App-Übertragung“: Aufnahmen kommen per Bluetooth im Hintergrund, wenn der Rekorder in der
Nähe ist.

**Entscheidung:** Ein Schalter „Automatisch übertragen“ auf dem Plaud-Bildschirm, einschaltbar, während ein
eingerichteter Rekorder verbunden ist. Ab dann gilt für genau diesen Rekorder (`AutoSyncRecorder`, Kern
`core/plaud/PlaudAutoSync.kt`):

- **Verbinden ohne Tippen**, sobald er in Reichweite ist, auch mit geschlossener App, und beim Öffnen der App oder des
  Plaud-Bildschirms. Danach **verbunden bleiben**: Meldung 23 („Aufnahme beendet“, am eigenen Gerät beobachtet,
  `plaud-protokoll.md`) löst „Liste aktualisieren“ aus, zur Sicherheit zusätzlich alle 5 min. Reißt die Verbindung ab
  (außer Reichweite), wartet die App wieder auf den Rekorder.
- **Nur neue Aufnahmen** laden: die beim Einschalten neueste `session_id` wird gemerkt (`newerThan`), nur spätere werden
  automatisch geladen. Ältere bleiben bei „Neue Aufnahmen laden“, damit ein voller Rekorder nicht ungefragt Stunden
  über Bluetooth schickt. Danach entschlüsseln und transkribieren wie gehabt.
- **Nur lesende Befehle** (Handshake 1, Liste 26, Download 28), wie beim Tippen; nichts Neues an den Rekorder.
- **Wiederholen mit Abstand** (`AutoSyncPolicy`): nach einem Fehlschlag 30 s, 1, 2, 5, 10 min; nimmt der Rekorder gerade
  auf (Handshake-Status 2, [PA]), mindestens 1 min. Nach 6 Fehlschlägen in Folge Pause, bis die App geöffnet wird (Android
  auch: bis der Rekorder wieder auftaucht). „Trennen“ oder „Abbrechen“ pausiert bis zum nächsten Öffnen des
  Plaud-Bildschirms.

**Android:** Der Rekorder wird beim Einschalten ein Begleitgerät (`CompanionDeviceManager`, ein Systemdialog).
Android sucht dann selbst nach ihm und startet `PlaudPresenceService`, wenn er in Reichweite kommt, auch bei
geschlossener App. Die Zuordnung erlaubt außerdem, den Vordergrunddienst aus dem Hintergrund zu starten
(`REQUEST_COMPANION_START_FOREGROUND_SERVICES_FROM_BACKGROUND`), also auch die Transkription direkt nach dem Laden.
Solange Offscribe verbunden ist oder auf den nächsten Versuch wartet, läuft `PlaudTransferService` mit einer Benachrichtigung
(„Pausieren“). Ausschalten löst die Zuordnung wieder.

**iOS:** Eine wartende Verbindung (`CBCentralManager.connect` ohne Zeitlimit): iOS hält sie auch im Hintergrund und weckt
die App, sobald der Rekorder in Reichweite ist. Der Central Manager hat eine Restore-ID, die Modelle entstehen beim
Start der App (`AppModels`), damit iOS die App dafür auch neu starten kann (Bluetooth State Restoration). Ehrliche Grenzen
(Apple TN3115, `bluetooth-central`):

- **Weggewischt = aus.** Beendet der Nutzer Offscribe im App-Umschalter, startet iOS die App für Bluetooth nicht mehr neu,
  bis sie wieder geöffnet wird. Ab iOS 26 gilt eine Ausnahme nur für Apps mit AccessorySetupKit (nicht eingebaut,
  möglicher nächster Schritt).
- **Neustart:** erst nach dem ersten Entsperren. Bluetooth in den Einstellungen aus- und eingeschaltet: ebenfalls erst
  nach dem nächsten Öffnen.
- **Kurze Rechenzeit im Hintergrund.** iOS weckt die App für jedes Bluetooth-Ereignis nur kurz; das Laden lebt davon,
  dass ständig Pakete kommen (zusätzlich `beginBackgroundTask`). Ob eine lange Aufnahme bei gesperrtem Bildschirm
  durchläuft, ist am Gerät ungeprüft. Bricht es ab, geht es beim nächsten Verbinden an derselben Stelle weiter.
- **Transkription erst beim Öffnen:** die lange Aufgabe (`BGContinuedProcessingTask`) darf nur aus dem Vordergrund
  starten. Im Hintergrund geladene Aufnahmen warten bis zum Öffnen der App.
- **Pausen zwischen Versuchen** kann eine App im Hintergrund nicht lange abwarten: dort höchstens 20 s, danach wartet
  wieder die Verbindungsanfrage; nach 6 Fehlschlägen Pause bis zum Öffnen.
- **AltStore:** läuft das 7-Tage-Zertifikat ab, startet die App gar nicht mehr, auch nicht im Hintergrund.

**Beide:** Solange Offscribe verbunden bleibt, kann sich die Plaud-App nicht mit dem Rekorder verbinden (eine
Verbindung gleichzeitig, unbestätigt). Wie stark das dauerhafte Verbinden den Akku des Rekorders belastet, ist am Gerät
zu prüfen; der Rekorder sendet verbunden etwa alle 10 s Meldung 138 (`plaud-protokoll.md`).


**Nachtrag (2026-12-11, iOS):** Der Nutzer musste nach längerer Zeit oder nach dem Schließen immer wieder selbst
„Rekorder suchen“ und „Verbinden“ tippen, obwohl Offscribe den Rekorder über sein Funksignal erkannte. Vermutete Ursache
(unbestätigt): der Rekorder wechselt seine Bluetooth-Adresse (docs/plaud-protokoll.md), iOS gibt ihm dann eine neue
Kennung, und die wartende Verbindung zur alten kommt nie zustande. Offscribe sucht deshalb beim Warten zusätzlich nach
dem Dienst 0x504C aus der Werbung des Rekorders (geht auch im Hintergrund), vergleicht die Seriennummer und verbindet
mit der neuen Kennung. Gespeichert wird sie erst nach erfolgreichem Entsperren. Grenze: die Seriennummer steht offen in
der Werbung; ein Gerät, das sie nachahmt, bekäme den Verbindungsversuch (wie beim Tippen auf „Verbinden“ nach einer Suche). Android hat dieselbe Grenze (Begleitgerät über die Adresse), dort ungeprüft.

**Nachtrag (2026-12-12, gelöschte Aufnahmen):** Der Nutzer löschte eine geladene Plaud-Aufnahme in Offscribe; nach dem
Schließen und Öffnen lud „Automatisch übertragen“ sie wieder vom Rekorder, man bekam sie also nie weg. Ursache: der
Rekorder behält jede Aufnahme (harte Regel 2), und als „auf dem Handy“ galt nur, was einen Ordner mit `plaud.bin` hat.
Offscribe merkt sich deshalb gelöschte Plaud-Aufnahmen (Seriennummer und `session_id`) in `plaud-geloescht.txt` im
Aufnahmeordner (nur auf dem Handy, Kern `DeletedPlaudRecordings`). Automatisch übertragen und „Neue Aufnahmen laden“
lassen sie aus; von Hand ausgewählt oder mit „Laden und abspielen“ lädt Offscribe sie wieder und streicht sie von der
Liste. Die Liste auf dem Rekorder-Bildschirm zeigt sie als „gelöscht, wird nicht automatisch geladen“ und liest beim
Öffnen des Bildschirms den Stand auf dem Handy neu (vorher galt eine eben gelöschte Aufnahme bis zum nächsten
Aktualisieren weiter als „auf dem Handy“). Am Gerät ungeprüft.

## E-026: Sprechertrennung mit der Segmentierung von pyannote community-1, kleine Sprecher anschließen (2026-12-10)

**Kontext:** Im Raum zerfallen Personen weiter in mehrere Sprecher (iPhone: 7 statt 4), CallHome hatte 19 % DER.
Der Nutzer wollte wissen, was die Großen nutzen, und es testen. Benchmark: `docs/benchmark.md`
„Sprechertrennung: community-1“.

**Entscheidung:**

- Segmentierung: statt pyannote segmentation-3.0 (int8) die Segmentierung aus pyannote speaker-diarization-community-1
  (CC BY 4.0), von uns nach ONNX exportiert (fp32, 5,9 MB; int8 war deutlich schlechter). Embedding (CAM++ zh_en) und
  FastClustering bleiben. Die volle community-1-Pipeline (PyTorch, PLDA, VBx) ist für die App zu schwer und im Raum
  nicht besser.
- Cluster-Schwelle 0,8 → 0,75. Danach wie bisher Zusammenlegen nach `RecognitionPolicy` (E-023), dann neu:
  Sprecher mit weniger als 10 s Sprache gehen an den ähnlichsten größeren (`DiarizationSettings.MIN_SPEAKER_SECONDS`).
  Gibt es keinen größeren, bleibt alles getrennt.
- Ergebnis (sauber / Raum / CallHome): DER 3,8 / 15,1 / 19,4 % → 3,1 / 8,3 / 8,9 %; zu viele Sprecher im Raum 9 → 2.
- Hosting: Die ONNX-Datei liegt im öffentlichen Repo `maxx1337/offscribe-models` (mit Export-Skript und Hinweis auf
  die Änderung, wie CC BY verlangt) und wird beim Bauen über eine feste Commit-URL von `raw.githubusercontent.com`
  geladen, SHA-256 geprüft (Gradle, iOS-Skript, `BundledModels`, `bench/offbench/config.py`).
- Namensnennung in der App: Testbildschirm, bei „Sprecher erkennen“ (`BundledModels.SPEAKER_ATTRIBUTION`),
  und `THIRD_PARTY_NOTICES.md`.
- DiariZen (bestes offenes System) scheidet aus: Gewichte CC BY-NC 4.0. NVIDIA Sortformer: höchstens 4 Sprecher.
  Cloud-Dienste (pyannoteAI, AssemblyAI usw.) verbietet Regel 1.

**Folgen und Einschränkungen:** Wer in einer Aufnahme insgesamt weniger als 10 s spricht, wird einem anderen
Sprecher zugeschlagen; „Zu viele?“ und „dieselbe Stimme wie“ (E-023) bleiben für den Rest. Schwelle und 10 s sind auf
denselben Testdaten gewählt. Rechenzeit und Speicher der größeren Segmentierung am Handy sind ungeprüft.

## E-027: iOS: über den iBeacon des Rekorders wecken (2026-12-10)

**Kontext:** Die wartende Verbindung aus E-025 endet, wenn der Nutzer Offscribe wegwischt oder das iPhone neu startet
(Apple TN3115). Die Plaud-App kommt darum herum: Mit „Autom. App-Übertragung“ sendet der Rekorder einen iBeacon, dessen
UUID aus der Seriennummer besteht (`plaud-protokoll.md`, am eigenen Gerät beobachtet), und die Plaud-App verlangt Standort
„Immer“, um „gekoppelte Geräte in der Nähe zu erkennen“. Der Nutzer wollte das als eigenen Schalter (2026-12-10).

**Entscheidung:** Unter „Automatisch übertragen“ ein zweiter Schalter **„Auch bei geschlossener App“** (anfangs „Über den
Beacon wecken“; der Nutzer wollte kein Fachwort und eine Erklärung, warum der Standort nötig ist, 2026-12-10) (nur iOS, nur wenn
Automatisch übertragen an ist):

- **Regionsüberwachung** (`CLLocationManager.startMonitoring`, `PlaudBeaconWatch.swift`) für die **zehn UUIDs** des
  eingerichteten Rekorders (`PlaudBeacon.uuids`: die ersten 15 Zeichen der Seriennummer als ASCII plus Zähler 0–9; die
  Seriennummer steht nur auf dem iPhone, nie im Repo). iOS hält die Regionen über Neustarts der App und startet sie im
  Hintergrund, wenn eine betreten wird. Laut Apple (Entwicklerforen, Thread 701377) ist Regionsüberwachung der einzige
  Standortdienst, der eine weggewischte App wieder startet; ein einzelner Bericht sagt, unter iOS 26 nicht mehr
  (Thread 826964). Am Gerät zu prüfen, ebenso nach einem Neustart.
  Beim Betreten verbindet Offscribe wie in E-025; Fehlschläge zählen höchstens alle 10 min neu, ein „Trennen“ bleibt.
- **Standort „Immer“** ist nötig, mit „Beim Verwenden“ weckt iOS nicht. Offscribe liest dabei **keinen Ort** und speichert
  nichts davon; nichts verlässt das iPhone (harte Regel 1 bleibt). Kein Hintergrundmodus `location`.
- **Abfrage in zwei Schritten** (Nutzer, 2026-12-11: nach der ersten Abfrage stand nur „Beim Verwenden“): direkt nach
  „Immer“ zu fragen gibt seit iOS 13.4 nur eine vorläufige Erlaubnis. Offscribe fragt deshalb erst „Beim Verwenden“
  und gleich danach „Immer“ (iOS zeigt diese Frage einmal). Steht es danach nicht auf „Immer“, führt ein Knopf in die
  Einstellungen von Offscribe.
- **Voraussetzung:** Der Rekorder sendet den Beacon nur mit eingeschalteter „Autom. App-Übertragung“ in der Plaud-App
  (Nutzer). Offscribe schaltet das nicht selbst (nur lesende Befehle, harte Regel 2; abgelöst durch E-029, seitdem schaltet Offscribe es). Ist die Plaud-App dabei aktiv, kann
  sie die Aufnahmen ebenfalls übertragen und je nach ihren Einstellungen in Plauds Cloud laden; wer das nicht will, nimmt
  der Plaud-App danach in den iOS-Einstellungen Bluetooth weg. Ob der Rekorder den Beacon dann weiter sendet, ist
  unbestätigt.

**Android:** nicht nötig, das Begleitgerät aus E-025 übersteht Wegwischen und Neustart.

**Offen:** ob der Beacon nur während einer Aufnahme kommt (dann weckt er beim Aufnehmen, geladen wird nach Meldung 23).

## E-028: Eigene Stimme einsprechen (2026-12-10)

**Anlass:** Der Nutzer will die eigene Stimme einmal hinterlegen, damit Offscribe ihn in Aufnahmen von selbst erkennt
(2026-12-10), mit Fokus auf einfache Bedienung.

**Wo:** Eine Karte **„Deine Stimme“** oben im Reiter **Sprecher** (dort, wo man Stimmen verwaltet, und beim ersten
Öffnen sichtbar) und ein Eintrag **„Meine Stimme“** unter **Einstellungen → Aufnahmen**. Beide öffnen denselben
Bildschirm. Kein Zwang beim ersten Start: Offscribe ist auch ohne eigene Stimme vollständig nutzbar.

**Ablauf:** Kurze Erklärung in drei Schritten, Hinweis „Bleibt auf deinem Handy“, Name (oder sich selbst aus den
schon benannten Personen wählen, damit es eine Person bleibt), **„Los geht’s“**. Dann einen festen Text vorlesen
(`OwnVoice.READING_TEXT`, alltägliche Sätze, Zahlen, ein Pangramm, nichts Persönliches): Fortschritt bis 30 s,
Pegelanzeige, **Fertig** ab 20 s, Schluss nach 60 s. Das Audio bleibt im Speicher (Android `AudioRecord`, iOS
`SampleCollector` in `MicrophoneCapture`), wird nie als Datei geschrieben und danach verworfen.

**Auswertung:** dieselbe Sprechertrennung wie bei Aufnahmen (Segmentierung, CAM++, `RecordingSpeakers`), dann
`OwnVoice.check`: genau eine Stimme mit Embedding und mindestens 12 s Sprache (über `CONFIDENT_SPEECH_SECONDS`, damit
der Abdruck einem „ganzen Cluster“ aus dem Benchmark entspricht). Kurze Geräusche unter 10 s hängt die Trennung an
die Hauptstimme, ohne deren Embedding zu ändern (E-026). Eine zweite Stimme mit 10 s oder mehr → „mehrere Stimmen“,
neu versuchen. Meldungen in einfacher Sprache (`OwnVoice.problem`).

**Speichern:** `OwnVoice.enroll` legt die Person an oder nimmt die gewählte, trägt die Einwilligung „Eigene Stimme,
selbst eingesprochen“ ein (nur wenn keine da ist) und merkt sie als `SpeakerDatabase.ownSpeakerId`. Neu einsprechen
ersetzt den Abdruck der eigenen Person (ein schlechter erster Versuch verschwindet); wählt man eine bisher andere
Person, wird das Einsprechen zu ihrem bisherigen Abdruck addiert. Wechselt „du“ zu einer anderen Person, verliert die
bisherige ihren Abdruck (zwei Personen mit derselben Stimme würden sich jeden Vorschlag streitig machen). **Stimme
löschen** = Einwilligung widerrufen (löscht den Abdruck, E-011) und Markierung entfernen; der Name bleibt.
Dateiformat der Datenbank Version 2 (`ownId` nach `nextId`); Version 1 wird weiter gelesen.

**Anzeige:** Ein **sicherer** Vorschlag (`MatchStrength.CONFIDENT`, ab 10 s Sprache über der Schwelle) für die eigene
Stimme zeigt im Transkript gleich den Namen statt `S1 (Name?)`, Status „an deiner Stimme erkannt“. Das ist eine
bewusste Ausnahme von „nur vorschlagen“ (E-011), weil der Nutzer seine Stimme selbst und absichtlich hinterlegt hat
und nicht jede Aufnahme bestätigen will. Gespeichert, gelernt und exportiert (E-018) wird weiterhin nur, was bestätigt
ist; vorläufige Treffer bleiben `S1 (Name?)`.

**Unbestätigt:** Ob 30 s am Handy-Mikrofon reichen, um die Stimme in Plaud-Aufnahmen (anderes Mikrofon, Raum) sicher
zu erkennen; die Schwellen aus E-011 sind noch nicht mit echten Aufnahmen kalibriert. Jede Bestätigung in einer
Aufnahme verbessert den Abdruck.

## E-029: Das Funksignal des Rekorders („Autom. App-Übertragung“) aus Offscribe schalten (2026-12-11)

**Kontext:** Für E-027 musste der Nutzer „Autom. App-Übertragung“ in der Plaud-App einschalten, sonst sendet der
Rekorder keinen iBeacon. Der Nutzer wollte das aus Offscribe ein- und ausschalten (2026-12-10) und hat dafür einen
Bluetooth-Mitschnitt der Plaud-App geliefert (`plaud-protokoll.md`, 2026-12-11): Befehl 8 schreibt Einstellung 0x31
mit dem Wert 1 oder 0, der Rekorder bestätigt mit demselben Wert.

**Entscheidung:** Ausnahme von harter Regel 2 für **genau diese eine Einstellung**, mit der Bitte des Nutzers als Freigabe.
`PlaudPackets.writeAutoTransfer(on)` baut nur das Paket `01 08 00 02 31 00 0v 00 00 00`; `PlaudPackets.command` lässt
Befehl 8 weiterhin nicht zu, andere Einstellungen kann Offscribe also nicht schreiben, auch nicht lesen.

- **Wann:** iOS, Schalter „Auch bei geschlossener App“ an → Offscribe schreibt 1 sofort (wenn verbunden) und bei jedem
  Verbinden mit dem Rekorder von „Automatisch übertragen“ (wie die Plaud-App, die den Wert auch bei jedem Verbinden
  schreibt). Schalter oder Automatisch übertragen aus → 0, aber nur, wenn Offscribe selbst vorher 1 geschrieben hat (dann auch,
  wenn die Plaud-App es schon an hatte: lesen kann Offscribe die Einstellung nicht). Hat Offscribe nie 1 geschrieben,
  bleibt die Einstellung aus der Plaud-App unberührt. Während eines Downloads wartet das Schreiben, bis er fertig ist. Der zuletzt bestätigte Wert steht in den UserDefaults.
- **Android:** schreibt die Einstellung nicht (dort weckt das Begleitgerät, E-025).
- **Wichtig (bestätigt 2026-12-11):** Die Plaud-App lädt mit eingeschalteter Auto-Übertragung jede Aufnahme sofort und
  **löscht sie danach auf dem Rekorder** (Befehl 30, `plaud-protokoll.md`). Wer Offscribe nutzt, muss der Plaud-App
  Bluetooth entziehen oder ihre Auto-Übertragung auslassen; Offscribe schaltet das Funksignal selbst.
- **Folge:** Der Rekorder sendet den iBeacon dann auch ohne Plaud-App. Ist die Plaud-App installiert und darf Bluetooth,
  kann sie den Rekorder ebenfalls finden und Aufnahmen holen (je nach ihren Einstellungen in Plauds Cloud). Ob ihr
  eigener Schalter dann den Wert beim nächsten Verbinden wieder überschreibt, ist unbestätigt.

## E-030: Aufnahmemodus umstellen, Aufnahmesteuerung und Akkuabfrage einbauen (2026-12-11)

**Kontext:** E-024 erlaubte Start, Pause und Stopp, sobald das Format belegt ist, und verbot den Aufnahmemodus. Der zweite
Mitschnitt der Plaud-App (2026-12-11, `plaud-protokoll.md`) belegt beides. Der Nutzer hat danach den Aufnahmemodus
freigegeben („Den Modus kannst du auch umstellen“, 2026-12-11) und eine bessere Akku-Anzeige gewünscht.

**Entscheidung:** Eigene, kleine Bausteine in `PlaudPackets` (nicht über `command`):

- **Start** `01 14 00 | 01 00`, **Pause** 21 `<sid>`, **Weiter** 22 `<sid>`, **Stopp** 23 `01`, genau wie die Plaud-App.
  Das Live-Mitladen der Plaud-App (38, Download bis 0) baut Offscribe nicht nach.
- **Aufnahmemodus:** Befehl 8, Einstellung 0x20, Wert 0 Leistungsmodus, 1 Energiesparmodus, 2 adaptiv. Andere
  Einstellungen (Rauschunterdrückung usw.) bleiben verboten, ebenso Löschen (30), Reset, Binden und Firmware.
- **Akku:** Abfrage mit Befehl 9 ohne Nutzdaten (nur lesend, wie die Plaud-App), Antwort `[lädt u8][Prozent u8]`;
  dazu die Meldungen, die der Rekorder von sich aus schickt. Anzeige als Symbol mit Füllstand und Ladezustand.

**Folgen:** Regel 2 in `CLAUDE.md` nennt diese Ausnahmen.

## E-031: Rauschunterdrückung für Aufnahmen mit dem Handy (2026-12-11)

**Anlass:** Der Nutzer möchte die Aufnahme in der App verbessern und fragte nach Rauschunterdrückung (2026-12-11).

**Geprüfte Wege:**

- **System-Filter** (Android `NoiseSuppressor`/Quelle `VOICE_COMMUNICATION`, iOS Voice Processing): für Telefonate
  gebaut, je Handy verschieden, dämpfen entfernte Sprecher im Besprechungsraum und lassen sich nicht messen. Nicht genommen;
  Android bleibt bei `VOICE_RECOGNITION` (E-012).
- **RNNoise** (BSD, 48 kHz, C): bräuchte nativen Code in beiden Apps und war im Benchmark in jeder Lage schlechter,
  im Raum mit Gemurmel unbrauchbar (`benchmark.md`, Rauschunterdrückung).
- **Eigener Filter im gemeinsamen Kern** (`core/audio/AudioEnhancer`, reines Kotlin, gleich auf beiden Plattformen,
  mit `jvmTest` geprüft): genommen.

**Entscheidung:** `AudioEnhancer` läuft während der Aufnahme mit dem Handy-Mikrofon, bevor `audio.wav` geschrieben
wird: Hochpass 80 Hz, spektrale Rauschunterdrückung (Minimum-Statistik über ~1,5 s, Wiener-Gewinn mit
Entscheidungs-Rückkopplung) um höchstens 6 dB, langsame Pegelanpassung auf −23 dBFS Sprache (höchstens +18 dB,
Spitzen ≤ −1 dBFS, +1 dB/s). Verzögerung höchstens 32 ms, Rechenaufwand gering (zwei FFT mit 512 Punkten je 16 ms).
Schalter „Rauschunterdrückung“ unter Einstellungen › Aufnahmen, **Standard an**, gilt ab der nächsten Aufnahme
(Android `RecordingSettings`, iOS `RecordingSettings`/`EnhancingSink`). Plaud-Aufnahmen, Import und „Meine Stimme“
bleiben unverändert; das Original ohne Filter wird nicht zusätzlich gespeichert.

**Warum 6 dB:** Im Benchmark ist −6 dB in keiner Lage schlechter als ohne Filter (bei Lüftung 23,1 → 21,6 % WER) und
lässt die Sprechererkennung unverändert (EER 2,0 %). −12 dB verschlechterte die Erkennung im Raum mit Gemurmel
(15,4 → 17,5 %) und verdoppelte die EER der Stimmabdrücke (Stimmabdruck ungefiltert, Aufnahme gefiltert).

**Unbestätigt:** Klang und Wirkung an echten Handys und Räumen; ob die Pegelanpassung bei sehr lauten Räumen pumpt.
Datenschutz unverändert: alles läuft auf dem Gerät.

## E-032: Live-Aktivität während einer Aufnahme (iOS) und Aufnahmezeit (2026-12-11)

**Entscheidung:** Läuft eine Aufnahme (am Plaud-Rekorder oder mit dem iPhone-Mikrofon), zeigt iOS sie als
Live-Aktivität auf dem Sperrbildschirm und in der Dynamic Island: „Nimmt auf“/„Pausiert“, Gerät, Akku, laufende Zeit.
Nur während einer Aufnahme, keine dauernde Anzeige der Verbindung (Nutzer, 2026-12-11). Die Rekorder-Karte zeigt in
beiden Apps die Zeit groß über den Knöpfen. Umsetzung: Widget-Erweiterung `iosApp/LiveActivity` (reines Swift, ohne
Kotlin-Framework), Zustand in `iosApp/ActivityShared`, Steuerung `RecordingActivityController`; Zeit im Kern
`core/plaud/RecordingClock`.

**Gründe:** Der Rekorder schickt keine Laufzeit. Die Zeit kommt aus seinen Meldungen 20–23: Start aus der `session_id`
(Unix-Sekunden, einmal am Gerät beobachtet, `docs/plaud-protokoll.md`), wenn sie plausibel ist (höchstens 48 h alt,
höchstens 5 s in der Zukunft), sonst die Uhr des Handys; Pausen halten sie an. Live-Aktivitäten werden nur lokal
gestartet und aktualisiert, ohne Push: nichts verlässt das Handy (Regel 1).

**Grenzen:** iOS startet eine Live-Aktivität nur aus der sichtbaren App (`ActivityAuthorizationError.visibility`,
Apple-Entwicklerforum). Startet die Aufnahme am Rekorder, während Offscribe im Hintergrund ist, erscheint sie erst
beim nächsten Öffnen. Eine dauerhafte Aktivität „Verbunden“ wie bei Plaud würde das umgehen, wurde aber abgelehnt.
Verbindet Offscribe mitten in einer Aufnahme, ist die Zeit erst nach Pause oder Fortsetzen bekannt (dann ohne frühere
Pausen). Mit kostenloser Apple-ID braucht die Erweiterung eine zweite App-ID (`docs/ios-altstore.md`). Am Gerät
ungeprüft.

**Ergänzung (Nutzer, 2026-12-11): Knöpfe und Pegel.** Die Live-Aktivität hat Knöpfe Pausieren/Fortsetzen und
„Aufnahme beenden“ (Sperrbildschirm und aufgeklappte Dynamic Island), wie in Sprachmemos. `RecordingControlIntent`
(`LiveActivityIntent`, `iosApp/ActivityShared`) läuft im Prozess der App, im Hintergrund, ohne sie zu öffnen; die App
verbindet ihn beim Start über `RecordingControlBridge` mit dem iPhone-Mikrofon oder dem Rekorder (Befehle 21–23 über
die vorhandenen Bausteine, Regel 2). Die Knöpfe gehen ohne Entsperren und ohne App-Sperre (E-017), weil sie nichts von
der Aufnahme zeigen. Pausieren/Fortsetzen am Rekorder nur mit bekannter `session_id`; während einer Liste oder eines
Downloads wartet der Knopf bis zu 10 s. Aufnahmen mit dem iPhone lassen sich jetzt auch in der App pausieren: das
Mikrofon bleibt offen (iOS ließe es im Hintergrund nicht wieder starten), es wird nur nichts geschrieben.
Pegel: bei iPhone-Aufnahmen eine rote Wellenform (lautester Wert je ¼ s, die letzten 4 s, Punkte für das Kommende),
einmal pro Sekunde an die Live-Aktivität geschickt; Apple drosselt häufigere Aktualisierungen (Entwicklerforum, keine
feste Grenze veröffentlicht). Der Rekorder schickt keinen Pegel, dort zeigt die Aktivität keine Wellenform. Am Gerät
ungeprüft: ob iOS die sekündlichen Aktualisierungen bei langen Aufnahmen drosselt.

**Ergänzung (Nutzer, 2026-12-12): Aufnahme bei geschlossener App und Übertragung.** Startet der Rekorder eine Aufnahme,
während Offscribe im Hintergrund ist, kann iOS die Live-Aktivität dort nicht starten (nur aus der sichtbaren App, per
`LiveActivityIntent` nach einem Tipp des Nutzers oder per Push vom Server; Apple-Doku zu `Activity.request`,
Entwicklerforum Thread 818467). Push scheidet aus (Regel 1, und mit kostenloser Apple-ID gibt es kein Push). Stattdessen
zeigt Offscribe eine lokale Mitteilung „Rekorder nimmt auf“ (ohne Ton, nennt nur den Rekorder); Tippen öffnet die App,
die dann die Live-Aktivität startet. Die Erlaubnis für Mitteilungen fragt die App einmal im Vordergrund, sobald
„Automatisch übertragen“ an ist. Die Mitteilung verschwindet, sobald die Aktivität läuft oder die Aufnahme endet.
Nach dem Stoppen endet eine laufende Live-Aktivität des Rekorders nicht mehr sofort, sondern zeigt die Übertragung:
„Wartet auf die Übertragung …“ (bis 30 s, nur mit automatischer Übertragung), dann „Überträgt“ mit Prozent und Schritt,
am Ende „Auf dem iPhone“ oder „Übertragung unterbrochen“ für 10 min. Die Logik steht im Kern
(`core/plaud/TransferFollower`, getestet); Prozent nur in ganzen Schritten und höchstens alle 2 s. Eine Aktivität, die
erst bei der Übertragung nötig wäre, kann iOS im Hintergrund nicht starten: ohne Aktivität während der Aufnahme gibt es
keine Übertragungsanzeige. Die dauerhafte Aktivität „Verbunden“ bleibt abgelehnt, auch nach dem Test am Gerät
(Mitteilung kommt, Aktivität erst beim Öffnen; Nutzer 2026-12-12: so lassen, auch kein Knopf im Kontrollzentrum).


## E-033: Mehrere Aufnahmen verbinden und wieder trennen (2026-12-11)

**Anlass:** Der Nutzer möchte mehrere Aufnahmen zu einer verbinden, mit Transkript und Sprechern, und die einzelnen
Originale behalten, um sie später wieder trennen zu können (Nutzer, 2026-12-11).

**Entscheidung:**
- Die verbundene Aufnahme ist ein **neuer Ordner** mit Quelle `verbunden` (`RecordingSource.JOINED`). Die Teile bleiben
  unverändert liegen; `teile.txt` (`RecordingPartsCodec`) nennt sie in Abspielreihenfolge mit Versatz und Länge.
  Solange die verbundene Aufnahme existiert, blendet die Liste die Teile aus (abgeleitet aus allen `teile.txt`, kein
  zweiter Zustand). Plaud-Synchronisation findet die Teile weiter über Seriennummer und Sitzung, lädt also nichts doppelt.
- **Audio:** `audio.wav` (16 kHz mono) mit allen Teilen hintereinander, ohne Pause. Jeder Teil wird mit dem Leser der
  Transkription dekodiert (Plaud-Ogg ebenso), damit die Zeiten des Transkripts passen; die Versätze kommen aus den
  geschriebenen Samples. Kostet ~1,9 MB pro Minute zusätzlich (Prüfung `StorageCheck.beforeJoin`). Eine Komposition
  ohne eigene Audiodatei hätte Player, Wellenform, Export und Transkription auf beiden Plattformen umbauen müssen.
- **Transkript:** Haben alle Teile eines, wird es mit Versatz übernommen (mit Korrekturen; `transkript-original.tsv`
  aus den Originalfassungen). Sonst wird die verbundene Aufnahme danach als Ganzes transkribiert.
- **Sprecher** (`JoinedSpeakers.join`): dieselbe bestätigte Person in mehreren Teilen wird ein Sprecher; unentschiedene
  Sprecher verschiedener Teile werden zusammengelegt, wenn ihre Embeddings die Schwelle aus `RecognitionPolicy`
  erreichen (dieselbe Regel wie über die 10-min-Stücke einer Aufnahme, E-013). Sprecher eines Teils bleiben getrennt.
  **Unbestätigt** mit echten Aufnahmen.
- **Trennen** löscht nur die verbundene Aufnahme. Vorher gehen Änderungen zurück in die Teile (`RecordingMerge.split`):
  korrigierte Texte (nur wenn die Zeiten noch passen, also nicht neu transkribiert), Sprecher-Namen und von Hand
  zusammengelegte Sprecher. Ein in der verbundenen Aufnahme gelernter oder verworfener Stimmabdruck wird im Teil
  verworfen, damit keine Stimme doppelt gelernt wird (E-015). Teile ohne eigenes Transkript bekommen ihren Ausschnitt;
  ein Embedding dann nur in dem Teil, in dem der Sprecher am meisten spricht.
- **Löschen** einer verbundenen Aufnahme fragt: alle löschen (mit Teilen) oder nur trennen. Verbundene Aufnahmen lassen
  sich nicht noch einmal verbinden (erst trennen); höchstens 20 Teile.
- **Oberfläche (beide Apps):** „Auswählen“ in der Liste oder langes Drücken (iOS: Kontextmenü), Aufnahmen antippen,
  „Verbinden“; im Blatt Titel und Reihenfolge (nach Aufnahmezeit vorgeschlagen; Pfeile bzw. Ziehen, mit
  TalkBack/VoiceOver-Aktionen). In der Aufnahme „Teile (n)“ springt zu einem Teil, „In Teile trennen“ im Menü.

## E-034: Gesprochenes Wort beim Abspielen markieren (2026-12-12)

**Anlass:** Beim Abspielen soll im Transkript das gerade gesprochene Wort markiert sein, nicht nur der Satz (Nutzer, 2026-12-12).

**Entscheidung:**

- Wort-Zeiten kommen aus sherpa-onnx: Transducer-Modelle (FastConformer) liefern je Token eine Startzeit
  (geprüft mit sherpa-onnx 1.13.4, Python, am Testclip `de.wav`: Wörter bei 0,16 … 2,32 s). Der Kern
  (`core/asr/WordTiming`) fasst Tokens zu den Wörtern des normalisierten Texts zusammen (Satzzeichen hängen am Wort davor).
- Cohere Transcribe liefert keine Zeiten (sherpa-onnx dekodiert es mit `<|notimestamp|>`,
  `offline-recognizer-cohere-transcribe-impl.h`). Dann, bei älteren Transkripten und bei Korrekturen, die die Wortzahl
  ändern, werden die Zeiten innerhalb des Stücks (≤ 20 s) nach Wortlänge geschätzt.
- Ablage: optionale vierte Spalte in `transkript.tsv` (Millisekunden nach Stückbeginn, durch Kommas getrennt).
  Alte Dateien bleiben gültig. Verbinden/Trennen (E-033) verschiebt die Zeiten mit.
- Anzeige: im hervorgehobenen Satz das Wort in Akzentfarbe mit Kontrasttext (WCAG AA, wie die Hauptknöpfe); die Liste
  scrollt wie bisher satzweise mit. Position wird alle 100 ms abgefragt (vorher 200 ms).

## E-035: ECC-Sitzung für Plaud-Firmware V1.1.6 (Protokoll 22), Abruf des ECC-Kontoschlüssels (2026-12-16)

**Anlass:** Nach dem Firmware-Update auf V1.1.6 meldet der Note Pro Protokoll 22 und trennt nach der RSA-Signatur
(`0xFE10`). Ein Mitschnitt der Plaud-App zeigt die ECC-Sitzung (`0xFE36`, `0xFE30`, `0xFE31`, `0xFE34`,
`docs/plaud-protokoll.md`). Der Nutzer hat am 2026-12-16 entschieden, dass Offscribe sie lernt.

**Entscheidung:**

- **Eine Verbindung mehr (Erweiterung von E-002/E-016, Regel 1 in `CLAUDE.md`):** Bei der Plaud-Einrichtung holt
  `PlaudKeySetupRunner` zusätzlich den ECC-Schlüssel des Kontos: `GET /device-app/device/security/user-safe-key`
  an `*.plaud.ai`, mit demselben Nutzer-Token, nur bei der Einrichtung, nie im Hintergrund. Gesendet werden nur das
  Token und die üblichen Kopfzeilen, keine Nutzerdaten. Der Schlüssel liegt wie der RSA-Schlüssel im Schlüsselbund bzw.
  Keystore-geschützt. Schlägt der Abruf fehl, bleibt die RSA-Einrichtung gültig (ältere Firmware braucht ihn nicht).
- **Nur Wiederverbinden (auth_mode 2):** Offscribe baut nur die Sitzung zu einem Rekorder, der schon an das Konto
  gebunden ist. Die Erstkopplung (auth_mode 1 mit `verify-device`, `sign-auth`, Schlüsselübergabe `0xFE32`) bindet
  das Gerät und bleibt verboten (Regel 2). `0xFE36`/`0xFE31` richten wie `0xFE10`/`0xFE12` nur die Sitzung ein.
- **Schrittweise:** (1) Schlüssel abrufen und das Format prüfen; mit dem öffentlichen Teil lässt sich offline am
  Mitschnitt prüfen, was in `sig2` signiert wird. (2) ECC-Sitzung im Kern mit Simulator-Tests, P-256 über die
  Plattform (CryptoKit, JCA). (3) Falls Aufnahmen im Container Version 2 kommen: Inhaltsschlüssel per ECDH
  (`plaud-v2:audio-encrypt`, [PA]). Jede Annahme bleibt „unbestätigt“, bis das Gerät sie bestätigt.

**Risiko:** Formate und signierte Inhalte stammen aus [PA] und dem Mitschnitt, nicht aus einer Spezifikation. Plaud
kann sie mit jeder Firmware ändern.
