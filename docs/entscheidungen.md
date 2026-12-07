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
Internetberechtigung auskommen kann. Die Option "Sync in idle" am Rekorder muss aus sein, sonst lädt das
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

**Entscheidung:** Android nutzt sherpa-onnx 1.12.21 als vorkompilierte AAR mit dem Modell NVIDIA
`stt_de_fastconformer_hybrid_large_pc` (Transducer, int8, 136 MB). Grundlage ist `docs/benchmark.md`.

**Bezug der Bibliothek:** sherpa-onnx veröffentlicht keine Maven-Pakete. Der Maintainer spiegelt die
Release-AARs auf Hugging Face (`csukuangfj/sherpa-onnx-libs`). Gradle lädt die Datei von einem festen
Commit (`da78432e…`) und prüft zusätzlich ihre SHA-256 (`4ce353cd…43e74ef`, Task `verifySherpaOnnxAar`).
Die Bibliotheken sind auf 16-KB-Seiten ausgerichtet (geprüft mit `readelf` und `zipalign -P 16`).
Die App enthält nur `arm64-v8a` (Handys) und `x86_64` (Emulator).

**Versionsabstand:** Der Benchmark lief mit sherpa-onnx 2.0.3 (Python), die neueste gespiegelte
Android-AAR ist 1.12.21. Der Emulator-Test vergleicht die Ausgabe mit der von 2.0.3. Einziger beobachteter Unterschied: 1.12.21 setzt Leerzeichen vor Satzzeichen ("Ende , nur"); `TranscriptText.normalize` entfernt sie.

**Offen: Wie kommt das Modell aufs Handy?** Die App hat keine `INTERNET`-Berechtigung (E-001).
Bis zur Entscheidung wird das Modell per `adb push` kopiert (`docs/transkription-test.md`). Optionen:
1. Im APK mitliefern: APK etwa 220 MB, kein Netz nötig, jedes Update lädt das Modell neu.
2. Import aus einer Datei (z. B. ZIP über "Dateien"), mit Prüfsummen-Kontrolle.
3. Einmaliger Download: braucht die `INTERNET`-Berechtigung und damit eine Änderung an E-001.

**Noch nicht gelöst:** Lange Aufnahmen brauchen eine VAD-Segmentierung (Silero VAD). Der Testbildschirm
verarbeitet höchstens 300 s am Stück. iOS bindet sherpa-onnx später als xcframework ein.
