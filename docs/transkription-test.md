# Transkription auf dem Handy testen

Der Bildschirm **Sprachmodell** (unter **Einstellungen**) transkribiert eine Audiodatei (WAV, MP3, M4A, …) beliebiger Länge auf
dem Handy, ohne Netz. Lange Aufnahmen werden an Sprechpausen in Stücke von höchstens 20 s geteilt (E-009);
der Text erscheint Stück für Stück mit Zeitstempel. Die Transkription läuft weiter, wenn du die App verlässt
oder das Handy sperrst (E-010); „Abbrechen“ stoppt sie. Er dient
zum Messen von Geschwindigkeit und Speicher auf echten Geräten (Roadmap, Phase 2).

## Modell aufs Handy bringen

Die App lädt nichts aus dem Internet. Das Modell kommt einmalig über den Browser:

1. In der App **Einstellungen** → **Sprachmodell** → **Modell herunterladen**. Der Browser öffnet
   https://maxx1337.github.io/offscribe-models/.
2. Dort **ZIP herunterladen** (137 MB), warten, dann **Offscribe öffnen**.
3. Im Dateifenster unter *Downloads* die ZIP wählen. Die App prüft jede Datei und zeigt „Bereit“.
4. Die App bietet an, die ZIP zu löschen. Das Modell liegt dann nur noch im internen App-Speicher.

Ausweichweg: die vier Dateien von Hugging Face laden (Links unten auf der Seite) und alle vier zusammen
importieren.

**Für Entwickler per USB:**

```bash
scripts/fetch-asr-model.sh
```

```bash
adb push models/fastconformer-de-int8 /sdcard/Android/data/de.offscribe.android/files/models/
adb push models/cohere-transcribe-2-nano-int4 /sdcard/Android/data/de.offscribe.android/files/models/  # optional, 480 MB
```

Welches Modell transkribiert, stellt man unter Einstellungen → Sprachmodell ein (E-022).

**iPhone:** gleicher Ablauf. Safari legt die ZIP unter *Dateien → Downloads* ab. Wählbar sind die ZIP selbst,
der Ordner, den die Dateien-App beim Antippen der ZIP daraus entpackt, oder alle Einzeldateien des Modells
(FastConformer vier, Cohere Nano fünf).
Selbst gepackte, komprimierte ZIPs lehnt die iOS-App ab (siehe E-008). Danach bietet sie an, die ZIP zu löschen.
Installation der App ohne bezahlten Apple-Account: `ios-altstore.md`.

Die Android-App nimmt zuerst das importierte Modell, sonst das per adb kopierte, und prüft in beiden Fällen die
Prüfsummen. Beide Ordner verschwinden beim Deinstallieren der App.

## Messen

1. Eine WAV-Datei aufs Handy legen (PCM 16 Bit oder Float 32 Bit, beliebige Abtastrate, höchstens 300 s).
   Die iOS-App liest auch M4A und MP3 (z. B. aus Sprachmemos, über „In Dateien sichern“).
   `models/fastconformer-de-int8/de.wav` ist ein kurzer Beispielsatz.
2. **WAV-Datei wählen** (iOS: **Audiodatei wählen**).
3. Angezeigt werden Ladezeit des Modells, Rechenzeit inklusive Dekodieren, RTF (Rechenzeit / Audiodauer),
   die Zahl der Abschnitte und die
   Speicher-Spitze des App-Prozesses. **Messwerte kopieren** kopiert nur die Zahlen und das Gerät,
   nie den Text.

Die erste Transkription enthält das Laden des Modells. Für die RTF zählt der zweite Durchlauf.

## Automatischer Test

Lange Aufnahmen: `LongFormTranscriberTest` (Android) und `LongFormTranscriberTests` (iOS) setzen den Testsatz
8-mal mit Pausen zusammen und prüfen den zusammengesetzten Text.

**iOS:** `SpeechToTextTests` (iosApp/OffscribeTests) transkribiert denselben Satz im Simulator, die CI führt ihn im
Job „iOS tests + unsigned .ipa“ aus. Lokal (nur macOS): `scripts/fetch-asr-model.sh --ios-test`, dann in Xcode testen.
Ohne Modell wird der Test übersprungen.

**Android:**

`SpeechToTextTest` (androidTest) lädt das Modell im Emulator und prüft den erkannten Text. Die CI
führt ihn im Workflow `Android device tests` aus. Lokal braucht er einen Emulator oder ein Gerät:

```bash
scripts/fetch-asr-model.sh --test
```

```bash
./gradlew :androidApp:connectedDebugAndroidTest
```

## Im Hintergrund prüfen (E-010)

- **Android:** Beim ersten Mal nach Mitteilungen fragen lassen und erlauben. Lange Datei starten, App verlassen,
  Handy sperren. Die Mitteilung „Transkribiere …“ zeigt den Fortschritt, „Abbrechen“ dort stoppt. Am Ende kommt
  „Transkription fertig“; antippen öffnet die App mit dem Ergebnis.
- **iOS:** Lange Datei starten, App verlassen oder sperren. iOS zeigt oben bzw. auf dem Sperrbildschirm den Fortschritt.
  Steht unter dem Fortschritt in der App ein orangefarbener Hinweis „Läuft nur, solange die App offen ist (…)“, hat
  iOS die Hintergrundaufgabe nicht angenommen; bitte den Text in Klammern melden. App nicht im App-Umschalter
  wegwischen: das beendet die Transkription.
