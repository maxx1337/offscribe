# Gerätediagnose (Android und iOS)

Der Diagnose-Bildschirm klärt, ob ein Plaud-Rekorder das bekannte Protokoll 20 spricht.
Er **liest nur**: Bluetooth-Scan und auf Wunsch eine Abfrage der GATT-Dienste. Es wird nichts geschrieben,
nichts gekoppelt, nichts gelöscht.

## Installation

**Android:**

1. Im Repo unter **Actions** den neuesten erfolgreichen CI-Lauf auf `main` öffnen.
2. Unten bei **Artifacts** `offscribe-android-debug` laden und entpacken.
3. Die APK aufs Android-Handy bringen und installieren ("Installation aus unbekannten Quellen" erlauben).

**iOS:** Die unsignierte `.ipa` aus der CI per AltStore Classic installieren, siehe [ios-altstore.md](ios-altstore.md).

## Ablauf

1. Plaud-App auf allen Handys schließen; der Rekorder darf nicht mit einem anderen Gerät verbunden sein.
2. Rekorder einschalten bzw. aufwecken und neben das Handy legen.
3. Offscribe öffnen → **Einstellungen** → **Gerätediagnose** → **Suche starten**, Bluetooth-Berechtigung erlauben.
   Auf dem iPhone fragt iOS beim ersten Start der Suche nach Bluetooth; die Suche beginnt nach der Zustimmung.
4. Beim gefundenen Gerät **Dienste prüfen** tippen.
5. **Bericht kopieren** und den Text weitergeben. Die Seriennummer ist darin auf die ersten 4 Stellen gekürzt.

## Was das Ergebnis bedeutet

| Anzeige | Bedeutung |
|---|---|
| Unterstützt (RSA-Sitzung wie Protokoll 20) | Protokoll 20 wie die getesteten Note-Pro-Geräte; 21–29 (z. B. 22 nach Firmware-Update) werden wie 20 behandelt, unbestätigt. |
| Plaud erkannt, Protokoll noch nicht unterstützt | Z. B. Protokoll 30 (ECDH). Braucht eine zusätzliche Implementierung. |
| Plaud-Hinweise, aber unbekanntes Datenformat | Herstellerdaten passen nicht zum bekannten Aufbau. Rohdaten im Bericht helfen bei der Analyse. |

Erscheint gar kein Gerät: Schalter **Alle Bluetooth-Geräte zeigen** einschalten und erneut suchen.
Der Bericht enthält dann nur Plaud-Kandidaten; für die Analyse reicht in dem Fall ein Screenshot.

## Bekannte Grenzen

- Android drosselt Scans: höchstens etwa 5 Starts in 30 Sekunden. Ein Scan läuft 30 Sekunden.
- Die Berechtigung ist mit `neverForLocation` angefragt. Android filtert damit manche Beacon-Pakete;
  Plauds eigene Herstellerdaten (ID 0x005D) sind davon nach heutigem Wissen nicht betroffen (unbestätigt).
- **iOS** kennt keine MAC-Adressen. Statt ihrer zeigt der Bildschirm eine UUID, die iOS pro App vergibt;
  sie ist auf einem anderen Handy eine andere.
- **iOS** zeigt die MTU nicht direkt. Die Diagnose rechnet sie aus der größten Schreiblänge ohne Antwort
  zurück (`maximumWriteValueLength(.withoutResponse) + 3`). iOS handelt die MTU selbst aus; ob der Wert dem
  entspricht, was Android aushandelt, ist unbestätigt.
- **iOS** sucht nur im Vordergrund nach allen Geräten. Den Bildschirm während der Suche offen lassen.
- **iOS** liefert die Herstellerdaten als einen Block mit vorangestellter Firmen-ID (`kCBAdvDataManufacturerData`).
  `ScanObservation.fromRawManufacturerData` trennt sie, damit Auswertung und Bericht auf beiden Plattformen gleich sind.
- Eine Prüfung läuft auf iOS nur für ein Gerät gleichzeitig. Die Dienstsuche liest und abonniert keine
  Merkmale und koppelt nicht.
