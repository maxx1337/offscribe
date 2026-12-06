# Offscribe

Interne App für iOS und Android: Aufnahmen direkt vom Plaud-Rekorder aufs Handy laden und dort
transkribieren, mit wiederkehrender Sprechererkennung. **Ohne Plaud-Cloud.**

> Status: Fundament. Der gemeinsame Protokoll- und Krypto-Kern ist implementiert und gegen einen
> Geräte-Simulator getestet. Am echten Gerät ist noch nichts getestet (Testgerät steht aus).
> Bluetooth-Anbindung, Transkription und Sprechererkennung folgen, siehe [Roadmap](docs/roadmap.md).

## Wie es funktioniert

1. **Einmalige Einrichtung:** Plaud-Login, um die Schlüssel für den Rekorder zu holen
   (Signatur über die Seriennummer, RSA-Schlüsselpaar). Danach kein Kontakt mehr zu Plaud.
2. **Transfer:** Das Handy verbindet sich per Bluetooth (später WLAN-Hotspot des Geräts) und lädt die
   verschlüsselten Aufnahmen. Auf dem Rekorder wird nichts gelöscht.
3. **Entschlüsseln und prüfen:** Der Inhaltsschlüssel wird mit dem RSA-Schlüssel entpackt, die Datei
   zu Ogg Opus entschlüsselt und Seite für Seite geprüft.
4. **Transkription und Sprechererkennung** laufen auf dem Handy (geplant: sherpa-onnx).

## Dokumentation

- [Architektur](docs/architektur.md)
- [Plaud-Protokoll](docs/plaud-protokoll.md): was bekannt ist, mit Quellen
- [Gerätediagnose](docs/geraetediagnose.md): Testgerät prüfen
- [Entscheidungen](docs/entscheidungen.md)
- [Roadmap](docs/roadmap.md)
- [Regeln für KI-Agenten](CLAUDE.md)
- [Fremdcode und Lizenzen](THIRD_PARTY_NOTICES.md)

## Bauen

```bash
./gradlew :shared:jvmTest            # Kern-Tests
./gradlew :androidApp:assembleDebug  # Android-APK
```

iOS (nur macOS, Xcode 26): `brew install xcodegen`, dann `cd iosApp && xcodegen generate` und
`Offscribe.xcodeproj` öffnen. Für ein echtes iPhone braucht es einen Apple-Developer-Account.

Die CI baut beides bei jedem Push. Die Android-APK liegt als Artefakt `offscribe-android-debug` am CI-Lauf.
