# iOS-App aufs iPhone (AltStore Classic)

Ohne bezahlten Apple-Developer-Account lässt sich Offscribe mit **AltStore Classic** und einer kostenlosen
Apple-ID installieren (E-008). Die CI baut dafür eine unsignierte `.ipa`; AltStore signiert sie auf dem
eigenen Rechner bzw. iPhone.

## Einmalig einrichten

1. AltServer auf einem Mac oder Windows-PC installieren und AltStore Classic aufs iPhone bringen
   (Anleitung auf altstore.io). Am iPhone den Entwicklermodus einschalten
   (Einstellungen → Datenschutz & Sicherheit → Entwicklermodus), wenn iOS danach fragt.
2. In AltStore mit der kostenlosen Apple-ID anmelden.

## Offscribe installieren oder aktualisieren

1. GitHub → Actions → **CI** → letzter grüner Lauf auf `main` mit dem Job „iOS tests + unsigned .ipa“ →
   Artefakt **offscribe-ios-unsigned-ipa** herunterladen. Das Artefakt ist eine ZIP, darin liegt
   `Offscribe-<Version>-<Commit>-unsigned.ipa`. Artefakte verfallen nach 30 Tagen.
   In einem Pull Request baut die CI die `.ipa` nur, wenn er das Label **ios** trägt (Label setzen startet
   den Lauf). Ohne neuen Commit geht es auch über Actions → **CI** → **Run workflow** mit dem Branch des PR.
2. Die `.ipa` aufs iPhone bringen (z. B. Safari-Download und in der Dateien-App entpacken, oder AirDrop).
3. AltStore → **Meine Apps** → **+** → die `.ipa` wählen. AltStore signiert und installiert.

Die kostenlose Signatur gilt 7 Tage. AltStore erneuert sie, wenn AltServer im selben WLAN läuft
(oder per **Alle aktualisieren** in AltStore). Mit kostenloser Apple-ID sind höchstens 3 selbst signierte Apps
gleichzeitig aktiv. Offscribe bringt eine Widget-Erweiterung für die Live-Aktivität mit (laufende Aufnahme auf dem
Sperrbildschirm); AltStore braucht dafür eine zweite App-ID (kostenlose Apple-ID: höchstens 10 neue App-IDs pro
Woche). Fragt AltStore, ob es die Erweiterung entfernen soll, läuft Offscribe auch ohne, nur ohne Live-Aktivität.
Ob App-Daten (z. B. das importierte Modell) ein Update per AltStore überstehen, ist noch
nicht am Gerät geprüft.

## Modell laden

Wie unter Android, siehe `transkription-test.md`: **Einstellungen** → **Sprachmodell** → **Modell herunterladen** →
in Safari **ZIP herunterladen** → **Offscribe öffnen** → die ZIP unter *Downloads* wählen.

## Selbst bauen (nur macOS)

```bash
scripts/fetch-sherpa-onnx-ios.sh
```

```bash
cd iosApp && xcodegen generate && open Offscribe.xcodeproj
```
