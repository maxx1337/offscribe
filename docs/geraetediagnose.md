# Gerätediagnose (Android)

Der Diagnose-Bildschirm klärt, ob ein Plaud-Rekorder das bekannte Protokoll 20 spricht.
Er **liest nur**: Bluetooth-Scan und auf Wunsch eine Abfrage der GATT-Dienste. Es wird nichts geschrieben,
nichts gekoppelt, nichts gelöscht.

## Installation

1. Im Repo unter **Actions** den neuesten erfolgreichen CI-Lauf auf `main` öffnen.
2. Unten bei **Artifacts** `offscribe-android-debug` laden und entpacken.
3. Die APK aufs Android-Handy bringen und installieren ("Installation aus unbekannten Quellen" erlauben).

## Ablauf

1. Plaud-App auf allen Handys schließen; der Rekorder darf nicht mit einem anderen Gerät verbunden sein.
2. Rekorder einschalten bzw. aufwecken und neben das Handy legen.
3. Offscribe öffnen → **Gerätediagnose** → **Suche starten**, Bluetooth-Berechtigung erlauben.
4. Beim gefundenen Gerät **Dienste prüfen** tippen.
5. **Bericht kopieren** und den Text weitergeben. Die Seriennummer ist darin auf die ersten 4 Stellen gekürzt.

## Was das Ergebnis bedeutet

| Anzeige | Bedeutung |
|---|---|
| Unterstützt (Protokoll 20, bekannt) | Wie die getesteten Note-Pro-Geräte. Nächster Schritt: Bluetooth-Anbindung. |
| Plaud erkannt, Protokoll noch nicht unterstützt | Z. B. Protokoll 30 (ECDH). Braucht eine zusätzliche Implementierung. |
| Plaud-Hinweise, aber unbekanntes Datenformat | Herstellerdaten passen nicht zum bekannten Aufbau. Rohdaten im Bericht helfen bei der Analyse. |

Erscheint gar kein Gerät: Schalter **Alle Bluetooth-Geräte zeigen** einschalten und erneut suchen.
Der Bericht enthält dann nur Plaud-Kandidaten; für die Analyse reicht in dem Fall ein Screenshot.

## Bekannte Grenzen

- Android drosselt Scans: höchstens etwa 5 Starts in 30 Sekunden. Ein Scan läuft 30 Sekunden.
- Die Berechtigung ist mit `neverForLocation` angefragt. Android filtert damit manche Beacon-Pakete;
  Plauds eigene Herstellerdaten (ID 0x005D) sind davon nach heutigem Wissen nicht betroffen (unbestätigt).
- iOS hat den Bildschirm noch nicht (braucht Mac und Apple-Developer-Account zum Testen).
