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
