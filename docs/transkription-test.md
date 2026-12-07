# Transkription auf dem Handy testen

Der Bildschirm **Transkription testen** transkribiert eine WAV-Datei auf dem Handy, ohne Netz. Er dient
zum Messen von Geschwindigkeit und Speicher auf echten Geräten (Roadmap, Phase 2).

## Modell aufs Handy kopieren

Die App lädt nichts aus dem Internet. Das Modell kommt einmalig per USB aufs Handy:

```bash
scripts/fetch-asr-model.sh
```

```bash
adb push models/fastconformer-de-int8 /sdcard/Android/data/de.offscribe.android/files/models/
```

Das Skript lädt das Modell von einer festen Revision und prüft die SHA-256 jeder Datei. Die App prüft die
Summen beim Start des Bildschirms noch einmal. Der Ordner wird beim Deinstallieren der App gelöscht.

## Messen

1. Eine WAV-Datei aufs Handy legen (PCM 16 Bit oder Float 32 Bit, beliebige Abtastrate, höchstens 300 s).
   `models/fastconformer-de-int8/de.wav` ist ein kurzer Beispielsatz.
2. **WAV-Datei wählen**.
3. Angezeigt werden Ladezeit des Modells, Rechenzeit, RTF (Rechenzeit / Audiodauer) und die
   Speicher-Spitze des App-Prozesses. **Messwerte kopieren** kopiert nur die Zahlen und das Gerät,
   nie den Text.

Die erste Transkription enthält das Laden des Modells. Für die RTF zählt der zweite Durchlauf.

## Automatischer Test

`SpeechToTextTest` (androidTest) lädt das Modell im Emulator und prüft den erkannten Text. Die CI
führt ihn im Workflow `Android device tests` aus. Lokal braucht er einen Emulator oder ein Gerät:

```bash
scripts/fetch-asr-model.sh --test
```

```bash
./gradlew :androidApp:connectedDebugAndroidTest
```
