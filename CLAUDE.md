# Offscribe: Regeln für KI-Agenten

Offscribe ist eine interne iOS- und Android-App. Sie lädt Aufnahmen direkt von einem Plaud-Rekorder
(Bluetooth, später WLAN) aufs Handy und transkribiert sie dort, mit wiederkehrender Sprechererkennung.
**Audio, Transkripte und Stimmabdrücke verlassen das Handy nie, außer der Nutzer teilt eine Aufnahme ausdrücklich
über das Teilen-Menü (E-018). Stimmabdrücke nie.**

**Mehrere Agenten arbeiten parallel.** `docs/roadmap.md` ist die gemeinsame Aufgabenliste: vor jeder Code-Arbeit
`main` ziehen, Punkt dort als `[in Arbeit: <Wer>, <Datum>, <Branch>]` markieren und sofort auf `main` pushen.
Markierte Punkte nicht anfassen. Regeln oben in der Roadmap.

Lies vor größeren Änderungen: `docs/architektur.md`, `docs/plaud-protokoll.md`, `docs/entscheidungen.md`.

## Harte Regeln

1. **Keine Cloud für Nutzerdaten.** Kein Code darf Audio, Transkripte, Stimmabdrücke oder Metadaten
   an einen Server senden, auch nicht für Analytics, Crash-Reports oder Backups.
   Die einzige erlaubte Netzwerkverbindung ist die einmalige Schlüssel-Einrichtung bei Plaud
   (Login auf `web.plaud.ai`, dann `sn-sign`, `gen_key` und `security/user-safe-key` an `*.plaud.ai`), siehe
   `docs/entscheidungen.md` (E-002, E-016, E-035). Die Android-App hat `INTERNET` nur dafür; Netzwerkcode gibt es nur in
   `PlaudKeySetupRunner` (je Plattform). Jede weitere Verbindung braucht eine neue Entscheidung.
   Einzige Ausnahme für Nutzerdaten: Export über das Teilen-Menü des Systems, nur auf ausdrücklichen Tipp
   des Nutzers bei einer Aufnahme (E-018). Nie automatisch, nie im Hintergrund, nie Stimmabdrücke.
2. **Nur lesende Gerätebefehle.** Offscribe löscht, resettet, bindet und aktualisiert den Rekorder nie.
   `PlaudPackets.command` lässt nur Handshake (1), Liste (26) und Download (28) zu. Einzige freigegebene Ausnahme:
   die Einstellung „Autom. App-Übertragung“ (Befehl 8, Einstellung 0x31, nur `PlaudPackets.writeAutoTransfer`, E-029),
   Aufnahme starten/pausieren/fortsetzen/beenden (20–23), Aufnahmemodus (Einstellung 0x20) und Akkuabfrage (9),
   jeweils nur über die eigenen Bausteine in `PlaudPackets` (E-024, E-030).
   Erweitere das nicht ohne ausdrückliche Freigabe des Nutzers.
3. **Keine Geheimnisse ins Repo.** Keine echten Seriennummern, Signaturen, Schlüssel, Tokens oder
   Aufnahmen committen, auch nicht in Tests. Testdaten werden synthetisch erzeugt (`shared/src/commonTest/.../testing/`).
4. **Protokollwissen belegen.** Jede Aussage über das Plaud-Protokoll in Code oder Doku braucht eine
   Quelle (Repo + Datei) oder den Vermerk "unbestätigt". Am Gerät Beobachtetes wird mit Firmware und
   Protokollversion in `docs/plaud-protokoll.md` festgehalten.
5. **Krypto nicht "vereinfachen".** `shared/.../core/crypto` ist gegen RFC-8439-Vektoren und die JDK
   gegengeprüft. Änderungen nur mit grünen Tests in `commonTest` *und* `jvmTest`.

## Aufbau

| Pfad | Inhalt |
|---|---|
| `shared/` | Kotlin Multiplatform, gemeinsame Logik: Plaud-Protokoll, Krypto, Audio-Container. Ziele: `jvm` (Tests unter Linux), `android`, `iosArm64`, `iosSimulatorArm64` |
| `shared/src/commonMain/kotlin/de/offscribe/core/plaud` | Pakete, Antworten, Sitzungsverschlüsselung, `PlaudClient` (Ablauf), `PlaudLink` (Schnittstelle zur Bluetooth-Schicht) |
| `shared/src/commonMain/kotlin/de/offscribe/core/crypto` | ChaCha20, Poly1305, ChaCha20-Poly1305 (reines Kotlin), PEM, RSA-Schnittstelle |
| `shared/src/commonMain/kotlin/de/offscribe/core/audio` | PLAUD.AI-Container entschlüsseln, Ogg-Prüfung, `OggOpusDemuxer` + `OpusTrimmer` (Ogg Opus → Pakete für den Decoder der Plattform, E-014); `Waveform` (Pegel für die Wellenform des Players, Sprach-Maske aus dem Transkript, `PlaybackSpeed`); `AudioEnhancer` (Rauschunterdrückung, E-031) |
| `testdata/opus/` | Synthetische Ogg-Testdateien (Töne, `scripts/make-opus-testdata.py`), genutzt von `jvmTest`, Android-Geräte-Tests und iOS-Tests |
| `shared/src/jvmCommonMain` | JCA-Code für JVM und Android (RSA) |
| `shared/src/commonTest/.../testing` | `FakePlaudDevice` (Geräte-Simulator), Testdaten-Erzeuger |
| `shared/src/commonMain/kotlin/de/offscribe/core/diagnostics` | Auswertung von Scan- und GATT-Beobachtungen, Diagnosebericht |
| `shared/.../core/speakers` | `SpeakerDatabase` (Sprecher, Einwilligung, Stimmabdrücke, Vorschläge nach dauerabhängiger Schwelle), `SpeakerDatabaseCodec` (Dateiformat), E-011; `Diarization.kt` (Einstellungen, Cluster-Embedding, Zusammenführen über 10-min-Stücke, Sprecher je Textabschnitt), E-013; `SpeakerReview.kt` (`sprecher.tsv` je Aufnahme, Vorschläge, Benennen, E-015); `OwnVoice.kt` (eigene Stimme einsprechen, E-028) |
| `shared/.../core/recording` | Aufnahme-Ablage für beide Apps: Ordner-Layout, IDs, `info.txt`, `transkript.tsv` (Codecs); `AudioImport` (Titel, E-021); `core/audio/Pcm16Wav` schreibt/repariert den WAV-Kopf, E-012; `TranscriptEdits` (Korrekturen, `transkript-original.tsv`), `TranscriptionStatus` (`transkription-status.txt`) |
| `shared/.../core/recording/RecordingMerge.kt` | Aufnahmen verbinden und trennen (E-033): `teile.txt`, Transkript/Marken mit Versatz, `JoinedSpeakers` (speakers), Plattform: `RecordingJoiner` |
| `shared/.../core/errors`, `core/search`, `core/security`, `core/export` | Nutzer-Meldungen und Speicherprüfung (`StorageCheck`, `UserMessages`); Volltextsuche (`TranscriptSearch`); App-Sperre (`AppLock`, E-017); TXT/SRT/VTT zum Teilen (`TranscriptExport`, E-018) |
| `shared/.../core/asr` | `AsrModelSpec` (Modelldateien mit SHA-256, Vertrauensanker), `ModelInstaller` (Import aus ZIP oder Einzeldateien, in `jvmCommonMain`), `LongForm.kt` (VAD-Einstellungen, `SegmentPlanner`, `BundledModels`, E-009) |
| `androidApp/` | Android-App (Jetpack Compose), minSdk 31. `ble/` Scanner und GATT-Probe, `diagnostics/` Diagnose-Bildschirm, `asr/` Spracherkennung mit sherpa-onnx (E-007), `recording/` Aufnahme mit dem Mikrofon und Aufnahmeliste (E-012) |
| `bench/` | Python-Benchmark der Sprach- und Sprechermodelle, Ergebnisse in `docs/benchmark.md` |
| `scripts/fetch-speaker-model.sh` | CAM++ (28 MB) für Android-Debug per adb, Geräte-Tests (`--test`) und iOS (`--ios`); Android-Release holt es selbst (E-013) |
| `scripts/fetch-asr-model.sh` | Lädt beide Sprachmodelle (FastConformer, Cohere Nano; feste Revision, SHA-256 geprüft). Modelle nie committen |
| Repo `maxx1337/offscribe-models` | Öffentliche Download-Seite und Release-ZIP der Modelle. Neue Modellversion: dort `models/<id>.json` und hier `AsrModelSpec` gleich halten |
| `.claude/skills/` | JetBrains-Skills: AGP-9-Hinweise (u. a. kein NDK/JNI im KMP-Android-Plugin → native Bibliotheken wie sherpa-onnx gehören in ein App- oder klassisches Library-Modul) und Kotlin/Native-Build-Performance |
| `iosApp/` | iOS-App (SwiftUI), iOS 26+. Xcode-Projekt wird mit XcodeGen aus `project.yml` erzeugt. `Offscribe/Asr/` sherpa-onnx über die C-API (Bridging-Header), Modell-Import in Swift (E-008), lange Aufnahmen (E-009); `Offscribe/Diagnostics/` Gerätediagnose mit CoreBluetooth; `Offscribe/Recording/` Aufnahme mit AVAudioEngine und Aufnahmeliste (E-012); `OffscribeTests/` XCTest im Simulator |
| `scripts/fetch-sherpa-onnx-ios.sh` | Lädt die sherpa-onnx-xcframeworks und Silero VAD (feste HF-Revisionen, SHA-256) nach `iosApp/Vendor/` (gitignored); nötig vor `xcodegen` |

Plattformcode (Bluetooth, WLAN, Keychain/Keystore, Hintergrund, Transkription) bleibt nativ.
Die gemeinsame Logik spricht mit ihm über schmale Schnittstellen (`PlaudLink`, `RsaPkcs1Decryptor`, `RecordingSink`).

## Befehle

```bash
./gradlew :shared:jvmTest              # alle Kern-Tests, läuft unter Linux (schnell)
./gradlew :shared:testAndroidHostTest  # gemeinsame Tests auf dem Android-Ziel
./gradlew :androidApp:assembleDebug    # Android-APK
./gradlew :androidApp:verifyRoborazziDebug  # Screenshot-Tests der Android-Bildschirme (Robolectric, ohne Emulator); nach gewollter UI-Änderung recordRoborazziDebug und Bilder in androidApp/screenshots/ mitcommitten
scripts/fetch-asr-model.sh --test && ./gradlew :androidApp:connectedDebugAndroidTest  # Geräte-Tests (Emulator mit KVM; die Cloud-Sandbox hat keins, die CI schon)
./gradlew :shared:iosSimulatorArm64Test  # Kern-Tests unter iOS (nur macOS)
scripts/fetch-sherpa-onnx-ios.sh && cd iosApp && xcodegen generate  # Xcode-Projekt erzeugen (nur macOS)
```

Lokal braucht der Android-Build `local.properties` mit `sdk.dir=...` (nicht committen).
In der Cloud-Umgebung liegt das SDK unter `/home/user/android-sdk`.

## Arbeitsweise

- Neue Protokoll- oder Ablauflogik zuerst als reiner Zustandsautomat in `commonMain` mit Tests gegen
  `FakePlaudDevice`. Erweitere den Simulator, wenn du neues Geräteverhalten abbildest.
- Tests vor dem Commit: mindestens `./gradlew :shared:jvmTest`. Bei Android-Änderungen auch `assembleDebug`.
- iOS kann nur die CI (macOS-Runner) bauen. Prüfe nach dem Push den Lauf mit `gh run list`.
- Code und Bezeichner auf Englisch, Doku und UI-Texte auf Deutsch.
- Features über Pull Requests, außer der Nutzer sagt etwas anderes. Merge macht der Nutzer.
- Änderungen, die nur Markdown-Dateien mit Entscheidungen oder Planung betreffen (z. B. `docs/entscheidungen.md`,
  `docs/roadmap.md`, `CLAUDE.md`), direkt auf `main` committen, ohne PR (Nutzer, 2026-12-07). Code immer per PR.
- Antworten an den Nutzer auf Deutsch, kurz und präzise. Aussagen prüfen; Ungeprüftes als solches kennzeichnen.

## Aktueller Stand (2026-12-08)

- Fertig: Protokollkern mit Simulator, Krypto, Diagnose-Bildschirm (Android), ASR-Benchmark
  (`docs/benchmark.md`), sherpa-onnx in Android, Modell-Import über Download-Seite (E-007).
- Sprecher-Zuordnung im Kern fertig (E-011); Sprechertrennung und Embeddings in beiden Apps (E-013, `docs/sprechererkennung.md`).
  Sprecher-Oberfläche (E-015): Benennen und Bestätigen in der Aufnahmeliste, Bildschirm „Sprecher“ für Einwilligung
  und Löschen. Embeddings bleiben nur bis zur Entscheidung in der Aufnahme.
- Plaud-Rekorder in beiden Apps (E-016): Login auf web.plaud.ai in der App (einmalig), Schlüssel in Keystore/Keychain,
  Bluetooth-Link (`AndroidPlaudLink`, `PlaudBluetooth.swift` über `CallbackPlaudLink`), Download mit Fortsetzen
  (`PlaudSync`), Original `plaud.bin` bleibt, `audio.ogg` nach dem Entschlüsseln, dann Transkription.
  Android lädt im Hintergrund weiter (`PlaudTransferService`), iOS bittet um Hintergrundzeit. Einzelne Aufnahmen
  auswählen und „Laden und abspielen“ (`PlaudSync.pending(only)`, `PlaudDownloader.downloadOnly`).
  Markierungen per Knopfdruck (`PlaudMarkScanner`, `markierungen.txt`) im Player, Transkript und in der Liste. Swift-Adapter: `PlatformAdapters.kt`.
- Automatisch übertragen (E-025): Schalter auf dem Plaud-Bildschirm; verbindet in Reichweite ohne Tippen, bleibt verbunden,
  lädt nur Aufnahmen nach dem Einschalten (`AutoSyncRecorder`, `AutoSyncPolicy`). Android über `CompanionDeviceManager`
  (`PlaudPresenceService`), iOS über eine wartende Verbindung mit State Restoration (`AppModels` beim Start). iOS-Grenzen in E-025.
  iOS kann sich zusätzlich über den iBeacon des Rekorders wecken lassen (E-027, `PlaudBeaconWatch`, Standort „Immer“);
  Offscribe schaltet das Funksignal am Rekorder dafür selbst ein und aus (E-029, Befehl 8, Einstellung 0x31).
- Rekorder-Karte (E-030): Akku als Symbol, Aufnahme starten/pausieren/fortsetzen/beenden und Aufnahmemodus in beiden Apps
  (`PlaudRecorderCard.kt`, `PlaudRecorderSection.swift`).
  Laufende Aufnahmezeit (`core/plaud/RecordingClock`) auf der Karte; iOS zeigt laufende Aufnahmen als Live-Aktivität
  (E-032, Widget-Erweiterung `iosApp/LiveActivity`, Zustand in `iosApp/ActivityShared`, nur während einer Aufnahme),
  mit Knöpfen Pausieren/Fortsetzen/Beenden (`RecordingControlIntent`) und Pegel-Wellenform bei iPhone-Aufnahmen.
  Nach dem Stoppen am Rekorder zeigt sie die Übertragung mit Fortschritt (`core/plaud/TransferFollower`); startet der
  Rekorder bei geschlossener App, kommt stattdessen eine lokale Mitteilung (iOS startet Aktivitäten nur im Vordergrund).
- Plaud-Testgerät ist seit 2026-12-09 da, die Prüfungen am Gerät stehen noch aus; Protokollversion der Flow Edition (20 oder 30)
  ist offen. WLAN und Protokoll 30 warten aufs Gerät (Nutzer, 2026-12-08).
- iOS: sherpa-onnx, Testbildschirm, Modell-Import mit Deeplink (E-008), Gerätediagnose (wie Android). Der Nutzer hat ein iPhone und keinen
  bezahlten Apple-Account: Testen per AltStore Classic. Die CI baut dafür eine unsignierte `.ipa`
  (Artefakt `offscribe-ios-unsigned-ipa`, Anleitung `docs/ios-altstore.md`).
- Ogg Opus (Plaud-Format) dekodieren beide Apps (E-014): gemeinsamer Demuxer, Android `MediaCodec`, iOS `AVAudioConverter`.
- Lange Aufnahmen: Silero VAD (in der App, unter 10 MB → eingebaut, E-009) teilt in Stücke ≤ 20 s, keine Längengrenze.
- Hintergrund (E-010): Android `TranscriptionJob` + Foreground-Service `TranscriptionService`; iOS `ContinuedProcessing`
  (`BGContinuedProcessingTask`, ein Bezeichner pro Durchgang, nur wenn die Bundle-ID zur Info.plist passt).
- Rauschunterdrückung (E-031): `core/audio/AudioEnhancer` (Hochpass, −6 dB Rauschen, Pegel) läuft bei Aufnahmen mit dem
  Handy vor dem Schreiben, Schalter unter Einstellungen › Aufnahmen (Standard an). Messung `bench/tools/denoise_eval.py`,
  `docs/benchmark.md`. Mehr als 6 dB verschlechtert Sprechererkennung und Raum-WER; RNNoise war schlechter.
- Aufnahme in der App (E-012): Android `PhoneRecorder` + Foreground-Service `RecordingService` (Typ `microphone`),
  iOS `PhoneRecorder`/`MicrophoneCapture` (Hintergrundmodus `audio`); nach dem Stoppen automatisch transkribieren.
  iOS teilt eine Erkennung (`AsrWorker.shared`) zwischen Testbildschirm und Aufnahmen.
- Phase 5 (Alltag): App-Sperre (E-017), klare Fehlerzustände, Abspielen und Mitlesen (`TranscriptFollower`, gesprochenes Wort markiert über `WordTiming`, E-034,
  Plaud-Ogg über temporäre WAV), Transkript bearbeiten und Suche über alle Transkripte sind in beiden Apps.
  Export über das Teilen-Menü auf ausdrücklichen Tipp (E-018, `core/export`, Android `RecordingExport` mit
  FileProvider nur für `cache/export/`). Backup ist zurückgestellt.
- Import (E-021): Audiodateien über „Importieren“ (Dateiauswahl) oder Teilen/„Öffnen mit“ in beiden Apps,
  umgewandelt in `audio.wav` (16 kHz mono), Quelle `import`, danach Transkription (Warteschlange, wenn eine läuft).
  Android `AudioImporter`, iOS `AudioImporter.swift`, Kern `core/recording/AudioImport`.
- UI/UX (E-019): vier Reiter (Aufnahmen, Rekorder, Sprecher, Einstellungen), eigene Ansicht pro Aufnahme, leere Zustände,
  Türkis mit Dunkelmodus, App-Icon, Banner/Snackbar, Barrierefreiheit; Screenshot-Tests (`androidApp/screenshots/`,
  iOS-UI-Test). Prüfung am Gerät offen.
- Zu viele Sprecher (E-023): ähnliche Stimmen werden nach `RecognitionPolicy` zusammengelegt; von Hand „Zu viele?“
  (Sprecherzahl) und „dieselbe Stimme wie“ (`RecordingSpeakerData.reducedTo`/`merged`). Raum-Test `bench/offbench/diarize_room.py`.
- Eigene Stimme (E-028): „Deine Stimme“ im Reiter Sprecher bzw. Einstellungen → Meine Stimme; ~30 s Text vorlesen
  (Audio nur im Speicher), `OwnVoice` im Kern, `SpeakerDatabase.ownSpeakerId` (Dateiformat v2); sicherer Treffer zeigt
  im Transkript gleich den Namen.
- Sprechertrennung (E-026): Segmentierung aus pyannote community-1 (fp32-ONNX, 5,9 MB, CC BY 4.0, aus
  `maxx1337/offscribe-models` per Commit-URL), Schwelle 0,75, Sprecher unter 10 s Sprache an den ähnlichsten größeren.
  Benchmark: Raum 15 → 8 %, CallHome 19 → 9 % DER. DiariZen ist nicht kommerziell nutzbar (CC BY-NC).
- Sprachmodelle (E-022): mehrere zur Auswahl (`AsrModelSpec.ALL`), FastConformer DE (Standard) und Cohere Transcribe 2
  Nano (4 Bit, 480 MB, halb so viele Fehler bei Hall und Lärm, `docs/benchmark.md` zweite Runde); Auswahl unter
  Einstellungen → Sprachmodell, eigener Ordner je Modell. sherpa-onnx 1.13.4.
- Aufnahmen verbinden (E-033): neue Aufnahme mit Quelle `verbunden`, `audio.wav` aller Teile, `teile.txt`; Teile bleiben
  unverändert und sind in der Liste ausgeblendet. Trennen schreibt Korrekturen und Sprecher zurück (`RecordingMerge.split`).
- Nächste Schritte: siehe `docs/roadmap.md` (Prüfungen am Gerät, Plaud-Testgerät).

## Umgebung und Stolpersteine

- **Cloud-Sandbox:** kein KVM, also kein Emulator. Geräte-Tests laufen nur in der CI
  (Workflow `Android device tests`, ~5–10 min, einmal 40 min ohne Log hängen geblieben; ein Neustart half).
- **Aus der Sandbox gesperrt:** GitHub-GraphQL (`gh pr create` usw.; PRs über `gh api repos/.../pulls`),
  Downloads von CI-Artefakten, `*.github.io`, die Pages-API, github.com-Releases von Fremdprojekten.
  Testfehler deshalb ins CI-Log schreiben lassen (Schritt "Print failed test details").
- **Hugging Face** ist erlaubt (inkl. `us.aws.cdn.hf.co`, `cas-server.xethub.hf.co`). sherpa-onnx gibt es nicht
  auf Maven: die AAR kommt als Ivy-Repo von einem festen HF-Commit, SHA-256 prüft `verifySherpaOnnxAar`.
  Neuere Versionen spiegelt der Maintainer in `csukuangfj2/sherpa-onnx-libs` (Android bis 2.0.3, iOS nur bis 1.13.4);
  die App nutzt 1.13.4 auf beiden Plattformen (E-022).
- **CAM++ (28 MB)** nur in Android-Release und iOS; Android-Debug braucht `adb push` (Nutzerwunsch, E-013).
- **Kleine Modelle (< 10 MB)** kommen beim Bauen von HF (Android-Task `fetchSileroVad`, iOS-Skript), die Segmentierung
  (E-026) von `raw.githubusercontent.com` (`maxx1337/offscribe-models`, feste Commit-URL), und liegen in der App;
  Hash steht dreimal (Gradle, Skript, `BundledModels`) und muss gleich bleiben.
- **sherpa-onnx 1.12.21** setzte Leerzeichen vor Satzzeichen; `TranscriptText.normalize` behebt das (bleibt drin).
- **Repo öffentlich (seit 2026-12-07):** neu angelegt ohne alte PR-Stände; das alte Repo hieß zuletzt `offscribe-alt`.
  Alles im Repo, in Commits und PR-Texten ist öffentlich: keine privaten E-Mail-Adressen, Namen oder Nutzerdaten.
- **CI-Minuten:** Standard-Runner (auch macOS) sind für öffentliche Repos kostenlos; die Regeln unten sparen trotzdem Zeit. Reine Doku-Änderungen starten keine CI; ein Ubuntu-Job
  `changes` (dorny/paths-filter) entscheidet, ob Android und iOS laufen. iOS läuft nur auf `main`, per
  „Run workflow“ oder in PRs mit Label `ios`. Bei PRs mit iOS-Code das Label erst setzen, wenn der PR
  fertig ist (jeder Push danach startet wieder macOS); vor dem Merge muss iOS einmal grün sein.
- **iOS-CI testet unsigniert:** kein Schlüsselbund im Simulator (`errSecMissingEntitlement`), Tests überspringen das.
  Swift-Fehler (ObjC-Brücke: kein `throws` mit `Bool`/`Int64`-Rückgabe; Swift 6 `Sendable`) sieht man nur dort;
  gemeinsamen Code vorher mit `./gradlew :shared:metadataCommonMainClasses` prüfen (fängt JVM-only-APIs).
- **Kotlin-Funktionen nie mit `new`, `alloc`, `copy`, `init` beginnen lassen**, wenn Swift sie implementiert oder aufruft:
  Kotlin/Native setzt `do` davor (`newEphemeral` → `doNewEphemeral`), die Swift-Klasse erfüllt das Protokoll dann nicht.
- **Kotlin-Maps mit Zahl-Schlüsseln (`Map<Int, …>`) nicht in Swift durchlaufen oder sortieren:** die Schlüssel kommen
  als `NSNumber` statt `KotlinInt`, Swift bricht mit `swift_dynamicCastFailure` ab (Absturz der Gerätediagnose,
  2026-12-09). Stattdessen Listen oder fertige Zeilen aus dem Kern liefern (`PlaudDiagnostics.manufacturerLines`).
- **iOS-CI:** Job „iOS tests + unsigned .ipa“ (macOS, nur wenn iOS-relevante Dateien geändert sind, in PRs nur mit Label `ios`) cacht
  `iosApp/Vendor` und das Testmodell. Kompilieren von Swift geht nur dort, nicht in der Cloud-Sandbox.
- **CI-Runner:** Emulator braucht mehr Platz als frei ist; der Workflow löscht vorher ungenutzte Toolchains.
- **Git:** `origin` holte anfangs nur `main`; für Feature-Branches ist `+refs/heads/feature/*` als Fetch-Refspec ergänzt.
- **Modellversion ändern:** `AsrModelSpec` hier und `models/<id>.json` in `maxx1337/offscribe-models` gleich halten,
  dort den Workflow "Modell-Release" starten und Link + ZIP-Prüfsumme in `site/index.html` anpassen.
- **`.gitignore` sperrt jeden Ordner `recordings/`** (Nutzerdaten). Code-Pakete heißen deshalb `recording` (Einzahl).
- **Google-Maven (`dl.google.com`) war in einer Sandbox-Sitzung gesperrt (403):** Dann baut nur die CI Android.
  Den gemeinsamen Kern kann man trotzdem testen: ein Wegwerf-Gradle-Projekt mit `kotlin("jvm")`, das
  `shared/src/commonMain`, `jvmCommonMain` und `commonTest` als Quellordner einbindet (Maven Central reicht).
- **Farben und Kontrast (WCAG AA, Nutzer 2026-12-11):** iOS-Hauptknöpfe nie `.borderedProminent` (weiße Schrift auf dem
  hellen Dunkelmodus-Türkis, 1,7:1), sondern `.filled`/`.tonal`/`.filledDestructive` aus `iosApp/Offscribe/UI/Theme.swift`;
  Status-Text `.errorText`/`.warningText`/`.successText` statt `.red`/`.orange`/`.green`. Android: `StatusColors`.
  Der iOS-CI-Simulator schaltet nicht in den Dunkelmodus (weder Startargument noch `XCUIDevice.appearance`).
- `bench/.cache` und `bench/.venv` (~5 GB) sind lokal und gitignored; Modelle liegen dort für schnelle Versuche.
