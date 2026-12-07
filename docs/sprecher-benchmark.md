# Sprechermodelle mit echten Aufnahmen vergleichen

Der Benchmark in `bench/` vergleicht Sprechertrennung (Segmentierung) und Stimmabdrücke (Embeddings) auf
**echten Aufnahmen mit Referenz**: Wer spricht wann. Bisher gab es nur synthetische Meetings aus Vorlesebuch-Sätzen
(`docs/benchmark.md`); die sagen wenig über ein echtes Besprechungszimmer mit einem Plaud-Mikrofon.

Die Auswertung läuft **auf deinem Rechner**. Aufnahmen, Referenzen und Ergebnisse mit Namen kommen nie ins Repo
(`bench/.gitignore`) und gehen an keinen Server.

## Was gemessen wird

Für jede Kombination aus Segmentierung und Embedding-Modell (`bench/offbench/config.py`):

| Messgröße | Bedeutung |
|---|---|
| DER (CV) | Diarization Error Rate, Collar ±0,25 s, Überlappung zählt mit. Cluster-Schwelle auf der Hälfte der Aufnahmen gewählt, auf der anderen gemessen |
| Miss / FA / Verwechslung | Anteile der DER: verpasste Sprache, Sprache erfunden, falscher Sprecher |
| Sprecherzahl | Wie oft die Zahl der Sprecher stimmt; DER mit vorgegebener Sprecherzahl als Obergrenze |
| App-Modus | Wie die App: Stücke à 10 min, Sprecher über die Stücke zusammengeführt (`RecordingSpeakers`, PR 11) |
| EER | Sprecherverifikation auf Referenz-Abschnitten (1,5–10 s, ohne Überlappung) |
| Wiedererkennung | Nur wenn Personen in mehreren Aufnahmen vorkommen: werden sie in der nächsten Aufnahme richtig erkannt (feste Schwellen und die Regel der App) |
| Größe, RTF, Speicher | Modelldateien; Rechenzeit/Audiodauer und Spitzen-RSS für ein 10-min-Stück mit 4 Threads |

Kandidaten: 3D-Speaker CAM++ (3 Varianten), ERes2Net (VoxCeleb, 200k), ERes2NetV2, WeSpeaker ResNet34 und CAM++,
NVIDIA TitaNet small/large, SpeakerNet; Segmentierung pyannote 3.0 und Reverb v1 (nicht kommerzielle Lizenz,
nur zum Vergleich).

## Was du liefern musst

**Aufnahmen**

- Am besten 6–10 echte Besprechungen, je 10–60 min, mit dem Plaud aufgenommen, so wie Offscribe sie später sieht.
- Mindestens 3–4 Personen, die in **mehreren** Aufnahmen vorkommen (sonst lässt sich die Wiedererkennung nicht
  messen), gern auch Aufnahmen mit Gästen.
- Format egal: WAV, MP3, OGG/Opus oder FLAC, mono oder stereo, jede Abtastrate.
- Alle Teilnehmer müssen einverstanden sein, dass die Aufnahme dafür ausgewertet wird.

**Referenz: wer spricht wann**, je Aufnahme eine Datei mit gleichem Namen:

- `<name>.txt` als **Audacity-Labelspur** (Audacity: Aufnahme öffnen, Bereich markieren, Strg+B, Kürzel
  eintippen; am Ende *Datei → Exportieren → Labels exportieren*). Ein Label je Redebeitrag:
  `Start<Tab>Ende<Tab>Sprecher`, Zeiten in Sekunden.
- oder `<name>.rttm` (Standardformat): `SPEAKER <name> 1 <Start> <Dauer> <NA> <NA> <Sprecher> <NA> <NA>`

Regeln für die Beschriftung:

- **Gleiche Person = gleiches Kürzel in allen Aufnahmen** (z. B. `anna`, `ben`). Keine echten Namen nötig,
  Kürzel reichen.
- Unbekannte oder Hintergrundstimmen mit `_` am Anfang (`_gast1`); sie zählen für die DER, nicht für die
  Wiedererkennung.
- Wenn zwei gleichzeitig sprechen: beide Labels überlappend setzen.
- Grenzen auf etwa ¼ s genau reicht. Pausen innerhalb eines Beitrags unter ca. 1 s nicht abtrennen.
- Aufwand grob 3–5-mal die Aufnahmedauer. Wer nicht alles beschriften will: nur einen Ausschnitt (z. B. 10 min)
  beschriften und eine Datei `<name>.uem` mit `<name> 1 <Start> <Ende>` dazulegen; gewertet wird dann nur dieser Teil.

**Ordner**, z. B. `~/offscribe-sprecher/`:

```
dataset.json            optional: {"name": "buero", "order": ["2026-12-01", "2026-12-03", ...]}
2026-12-01.mp3
2026-12-01.txt
2026-12-03.wav
2026-12-03.rttm
...
```

`order` = Reihenfolge der Aufnahmen (zeitlich), wichtig für die Wiedererkennung; ohne Angabe alphabetisch.

## Ausführen

```bash
cd bench
python3 -m venv .venv && .venv/bin/pip install -r requirements.lock.txt
.venv/bin/python run.py diarize-real --data ~/offscribe-sprecher  # lädt die Modelle bei Bedarf von HF (ca. 450 MB),
                                                                  # ca. 15 min je Modell und Stunde Audio (4 Kerne)
.venv/bin/python run.py report-real  --data ~/offscribe-sprecher  # -> results/real/<name>/summary.md
```

Bei vielen Stunden Audio zuerst nur die besten Kandidaten aus dem CallHome-Test rechnen. Einzelne Modelle: `--embeddings 3dspeaker-campplus-zh_en-advanced nemo-titanet-large`,
andere Segmentierung: `--segmentations reverb-v1`. Zwischenergebnisse liegen in `bench/.cache/real/<name>/`;
ein abgebrochener Lauf rechnet beim nächsten Mal nur Fehlendes. Während des Laufs keine anderen rechenintensiven
Programme, sonst stimmen RTF und Speicher nicht.

Ergebnisse unter `bench/results/real/<name>/` sind gitignored (sie enthalten Kürzel und Aufnahme-IDs).
Die Zusammenfassung `summary.md` kannst du weitergeben, wenn die Kürzel nichts verraten.

## Öffentlicher Test: CallHome Deutsch

Ohne eigene Aufnahmen: `tools/prepare_callhome_de.py` erzeugt 8 Ausschnitte (je 6 min) aus echten deutschen
Telefongesprächen (TalkBank CallHome, CC-BY-NC-SA-4.0, nur zur Auswertung). Die Referenz kommt aus den beiden
Telefonkanälen (Silero VAD je Kanal, nicht von Hand). Ergebnisse: `bench/results/real/callhome_de/summary.md`,
Bewertung in `docs/benchmark.md`.

Einschränkungen: nur 2 Seiten je Gespräch, Telefonband (8 kHz), keine wiederkehrenden Sprecher, Referenz
automatisch. Der Test prüft die Werkzeugkette und zeigt Unterschiede bei echter Spontansprache mit Überlappung,
ersetzt aber keine Plaud-Aufnahmen aus einem Raum.
