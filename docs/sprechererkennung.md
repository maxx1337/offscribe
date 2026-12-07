# Sprechererkennung testen

Der Bildschirm **Transkription testen** erkennt beim Transkribieren auch, wer wann spricht (Schalter
**Sprecher erkennen**, standardmäßig an). Im Ergebnis steht vor jedem Abschnitt ein Kürzel (`S1`, `S2`, …),
darunter je Sprecher die Sprechdauer und der Vorschlag der Sprecher-Datenbank. Bestätigen, Namen vergeben und
Einwilligung eintragen kommen mit der Sprecher-Oberfläche (Roadmap Phase 3); bis dahin ist die Datenbank leer und
jeder Sprecher „unbekannt“. Alles läuft auf dem Handy, ohne Netz (E-012).

Die Messwerte (zum Kopieren) enthalten die Zahl der Sprecher und die Zeit der Sprechererkennung, keine Namen
und keinen Text.

## Modelle

| Modell | Größe | Wo |
|---|---|---|
| pyannote segmentation-3.0 (int8, MIT) | 1,5 MB | immer in der App |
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
Stücken von 10 min gearbeitet (38 MB Audio). Innerhalb eines Stücks entscheidet sherpa-onnx; über Stücke hinweg
werden Sprecher nach Ähnlichkeit zusammengeführt (`RecordingSpeakers`). Aufnahmen bis 10 min laufen genau wie im
Benchmark. Ob das Zusammenführen bei echten Meetings über 10 min trägt, ist **unbestätigt**.

Abbrechen greift zwischen zwei Stücken: Während ein 10-min-Stück analysiert wird (grob 1 min, RTF ~0,1 im
Benchmark), dauert es bis zum Abbruch etwas.
