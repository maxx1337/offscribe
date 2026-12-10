# Sprechererkennung testen

Der Bildschirm **Sprachmodell** (unter **Einstellungen**) erkennt beim Transkribieren auch, wer wann spricht (Schalter
**Sprecher erkennen**, standardmäßig an). Im Ergebnis steht vor jedem Abschnitt ein Kürzel (`S1`, `S2`, …),
darunter je Sprecher die Sprechdauer und der Vorschlag der Sprecher-Datenbank. Bestätigt und benannt wird in der
Aufnahmeliste (siehe unten). Alles läuft auf dem Handy, ohne Netz (E-013).

## Sprecher benennen (E-015)

1. **Aufnahmen**: eine Aufnahme transkribieren (die Sprechererkennung läuft dabei mit) und öffnen, dann **Sprecher**.
2. Im Transkript steht vor jedem Abschnitt `S1`, `S2`, … oder `S1 (Anna?)`, wenn die Datenbank Anna vorschlägt.
3. Unter dem Transkript je Sprecher: **Bestätigen** übernimmt den Vorschlag, **Benennen**/**Ändern** wählt eine
   bekannte Person oder legt eine neue an. Für einen Stimmabdruck braucht die neue Person das Häkchen
   „Person hat eingewilligt …“ mit einem Vermerk, wie sie eingewilligt hat. Ohne Einwilligung wird nur der Name
   verwendet und die Person nicht wiedererkannt.
4. **Sprecher** (Reiter unten): Personen umbenennen, Einwilligung eintragen oder widerrufen (löscht den
   Stimmabdruck sofort), Stimmabdruck löschen, Person löschen, alle Stimmdaten löschen. Android: Person antippen;
   iPhone: lange drücken (oder wischen zum Löschen).

## Eigene Stimme (E-028)

**Sprecher** → Karte **Deine Stimme** → **Stimme einsprechen** (oder **Einstellungen** → **Meine Stimme**): Namen
eingeben oder sich aus der Liste wählen, dann den angezeigten Text etwa 30 Sekunden vorlesen und **Fertig** tippen
(ab 20 s möglich, nach 60 s Schluss). Danach steht in Aufnahmen, in denen die eigene Stimme sicher erkannt wird
(mindestens 10 s Sprache über der Schwelle), gleich der eigene Name statt `S1 (Name?)`, auch in älteren Aufnahmen.
Das ist weiter nur ein Vorschlag: **Bestätigen** lernt die Stimme dazu, **Ändern** korrigiert. **Neu einsprechen**
ersetzt den Stimmabdruck, **Stimme löschen** entfernt ihn samt Einwilligung (der Name bleibt). In der Personenliste
steht hinter dem eigenen Namen „(du)“.

**Zu viele Sprecher?** In einem Raum mit Nachhall zerfällt eine Stimme manchmal in mehrere Sprecher (E-023).
In der Sprecher-Ansicht fragt **Zu viele?**, wie viele Personen sprechen, und legt die ähnlichsten Stimmen
zusammen, bis es so viele sind. Für einzelne Sprecher: **Benennen**/**Ändern**, dann „dieselbe Stimme wie S1“.
Beides ist sofort fertig (ohne neue Analyse). **Neu transkribieren** stellt die automatische Erkennung wieder her.

Ein bestätigter Sprecher lernt einmal: danach ist sein Embedding aus der Aufnahme gelöscht. Wurde jemand falsch
bestätigt, unter **Sprecher** dessen Stimmabdruck löschen; er baut sich mit den nächsten Bestätigungen neu auf.

Die Messwerte (zum Kopieren) enthalten die Zahl der Sprecher und die Zeit der Sprechererkennung, keine Namen
und keinen Text.

## Modelle

| Modell | Größe | Wo |
|---|---|---|
| Segmentierung aus pyannote speaker-diarization-community-1 (fp32, nach ONNX exportiert, CC BY 4.0, E-026) | 5,9 MB | immer in der App |
| 3D-Speaker CAM++ zh_en advanced (Apache-2.0) | 28 MB | in Release-Builds (Android-Release, iOS-`.ipa` aus der CI); Debug-Builds: von Hand |

Quellen, Revisionen und Prüfsummen: `BundledModels` (gemeinsamer Code), `androidApp/build.gradle.kts`,
`scripts/fetch-sherpa-onnx-ios.sh`, `scripts/fetch-speaker-model.sh`. Die App prüft beide Dateien vor der ersten
Benutzung per SHA-256.

**Android-Debug-Build** (die APK aus der CI ist ein Debug-Build):

```bash
scripts/fetch-speaker-model.sh
```

```bash
adb push models/speakers/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx /sdcard/Android/data/de.offscribe.android/files/models/speakers/
```

Fehlt das Modell, transkribiert die App trotzdem und zeigt unter dem Ergebnis, wohin es gehört.

**iOS:** Das Skript `scripts/fetch-speaker-model.sh --ios` legt das Modell nach `iosApp/Vendor/models/speakers/`,
von dort kommt es ins App-Bundle. Die CI macht das für Tests und `.ipa`.

## Lange Aufnahmen

sherpa-onnx verarbeitet ein Audio-Array auf einmal. Damit der Speicher nicht mit der Länge wächst, wird in
Stücken von 10 min gearbeitet (38 MB Audio). Innerhalb eines Stücks entscheidet sherpa-onnx; danach werden Sprecher
nach Ähnlichkeit zusammengeführt (`RecordingSpeakers`, Schwelle nach Sprechdauer wie bei der Wiedererkennung),
über Stücke hinweg und seit E-023 auch innerhalb eines Stücks. Aufnahmen bis 10 min laufen genau wie im
Benchmark. Ob das Zusammenführen bei echten Meetings über 10 min trägt, ist **unbestätigt**.

Abbrechen greift zwischen zwei Stücken: Während ein 10-min-Stück analysiert wird (grob 1 min, RTF ~0,1 im
Benchmark), dauert es bis zum Abbruch etwas.
