# Offscribe Sprach-Benchmark

Reproduzierbarer Offline-Benchmark für die Phasen 2 und 3 der Roadmap: deutsche Spracherkennung (ASR)
und Diarisierung mit wiederkehrender Sprechererkennung, alles mit [sherpa-onnx](https://k2-fsa.github.io/sherpa/onnx/)
und ausschließlich öffentlichen Datensätzen. Ergebnisse und Bewertung: [`docs/benchmark.md`](../docs/benchmark.md).

Keine Nutzerdaten: Der Benchmark lädt nur öffentliche Datensätze und Modelle von Hugging Face und
sendet nichts irgendwohin.

## Voraussetzungen

- Linux, Python 3.13 (getestet; macOS nicht getestet), ca. 5 GB freier Platz
- Netz: `huggingface.co` und die HF-CDNs (`us.aws.cdn.hf.co`, `cas-server.xethub.hf.co`, `cas-bridge.xethub.hf.co`, `transfer.xethub.hf.co`), PyPI

```bash
cd bench
python3 -m venv .venv
.venv/bin/pip install -r requirements.lock.txt   # oder requirements.txt
```

## Ablauf

```bash
.venv/bin/python run.py download       # Datensätze + Modelle, feste HF-Commits (config.py)
.venv/bin/python run.py prepare-data   # Test-Teilmenge + synthetische Meetings erzeugen
.venv/bin/python run.py asr            # alle ASR-Modelle (je Modell ein Unterprozess)
.venv/bin/python run.py prepare-conv   # zweites Set: VoxPopuli + FLEURS im synthetischen Raum (offbench/conv.py)
.venv/bin/python run.py asr --set conv --models cohere-transcribe-2-nano-int4 fastconformer-de-large-int8
.venv/bin/python run.py report-conv    # -> results/asr_conv/summary.md
.venv/bin/python run.py diarize        # Diarisierung + Wiedererkennung, alle Embedding-Modelle
.venv/bin/python run.py report         # results/summary.md + results/summary.json
```

`run.py all` macht alles nacheinander. Einzelne Modelle: `run.py asr --models parakeet-tdt-0.6b-v3-int8`,
`run.py diarize --embeddings 3dspeaker-campplus-zh_en-advanced`. Schnelltest: `run.py asr --limit 5 --longform 0`.

Laufzeit auf 4 CPU-Kernen ohne GPU: ASR ca. 1,5 h ohne Whisper medium (RTF 1,8; im Bericht nur mit `--limit 40`
gemessen), Diarisierung ca. 1–1,5 h für alle vier Embedding-Modelle (Schwellen-Sweep mit 4 parallelen Prozessen;
Hypothesen werden in `.cache/diar_hyps/` zwischengespeichert, ein erneuter Lauf rechnet nur Neues).

**Sprechermodelle auf echten Aufnahmen** (eigene Aufnahmen mit Referenz oder CallHome Deutsch), Anleitung und
Datenformat in [`docs/sprecher-benchmark.md`](../docs/sprecher-benchmark.md):

```bash
.venv/bin/python tools/prepare_callhome_de.py                     # 8 × 6 min echte Telefongespräche (CC-BY-NC-SA)
.venv/bin/python run.py diarize-real --data .cache/real-src/callhome_de --chunk-seconds 180
.venv/bin/python run.py report-real  --data .cache/real-src/callhome_de
```

Zusätzlich für den Bericht ausgeführt:

```bash
.venv/bin/python run.py asr --models whisper-medium-int8 --limit 40 --longform 0
.venv/bin/python tools/longform_padding.py
.venv/bin/python tools/longform_padding.py whisper-large-v3-turbo-int8 zipformer-de-kroko-streaming
.venv/bin/python tools/check_wespeaker_cmn.py 120
```

Während eines Laufs keine anderen rechenintensiven Prozesse starten, sonst sind die RTF-Werte verfälscht.

## Aufbau

| Pfad | Inhalt |
|---|---|
| `run.py` | Einstiegspunkt mit Unterbefehlen |
| `offbench/config.py` | Pfade, Seeds, Threads, Datensatz- und Modell-Revisionen, Lizenzen |
| `offbench/download.py` | Download über `huggingface_hub` mit festen Commits nach `.cache/` |
| `offbench/data.py` | ASR-Teilmenge (FLEURS + MLS) und synthetische Meetings (MLS) mit RTTM |
| `offbench/asr.py` | WER/CER, RTF, Peak-RSS, Long-form-Transkription mit Silero-VAD |
| `offbench/conv.py`, `offbench/report_conv.py` | Zweites ASR-Set (freie Rede, synthetischer Raum) und seine Tabelle, `docs/benchmark.md` zweite Runde |
| `offbench/diarize.py` | DER, Sprecherverifikation (EER), Wiedererkennung über Meetings |
| `offbench/metrics.py` | Text-Normalisierung, WER (jiwer), DER (eigene Implementierung, gegen pyannote.metrics geprüft) |
| `offbench/report.py` | Zusammenfassung als Markdown und JSON |
| `offbench/realdata.py` | Ordnerformat für echte Aufnahmen (Audio + RTTM/Audacity-Labels, optional UEM) |
| `offbench/diarize_real.py` | Sprechermodelle auf echten Aufnahmen: DER mit Kreuzvalidierung, App-Modus (Stücke + Zusammenführen), EER, Wiedererkennung, RTF, Speicher |
| `offbench/report_real.py` | `results/real/<name>/summary.md` |
| `tools/prepare_callhome_de.py` | CallHome Deutsch (Stereo-Telefonate) → Ordnerformat, Referenz per VAD je Kanal |
| `tools/longform_padding.py` | Experiment: Kontext (±0,3 s) um VAD-Segmente bei Long-form-ASR |
| `tools/check_wespeaker_cmn.py` | Diagnose: WeSpeaker-Embeddings in sherpa-onnx vs. onnxruntime mit/ohne Mittelwertnormierung |
| `manifests/` | Ausgewählte Äußerungen mit Referenztext, Meeting-Aufbau, RTTM (klein, eingecheckt) |
| `results/` | Ergebnis-JSONs je Modell, `summary.md`, `summary.json` |
| `.cache/` | Datensätze, Modelle, erzeugtes Audio (gitignored, ca. 4,3 GB) |
| `.venv/` | Python-Umgebung (gitignored) |

## Methodik in Kürze

- **ASR-Testset:** 120 Sätze aus FLEURS `de_de` test (je Satz eine zufällige Aufnahme) und 100 Äußerungen aus
  MLS German test (alle 30 Test-Sprecher), Seed `20261206`, nur Äußerungen ≤ 28 s (Whisper-Fenster 30 s).
- **Normalisierung** (Referenz und Hypothese gleich): Kleinschreibung, Satzzeichen weg, Bindestrich → Leerzeichen,
  ß → ss, Ziffern → Zahlwörter (`num2words`, 1100–1999 als Jahreszahl), `%`/`€` → Wörter.
- **RTF** = reine Dekodierzeit / Audiodauer, ein Stream nach dem anderen, `num_threads=4`, nach einem Aufwärmlauf.
  **Peak-RSS** = `ru_maxrss` des Unterprozesses (Modell + Laufzeit + Python).
- **Synthetische Meetings:** 14 Meetings à 2,8–5 min aus 20 MLS-Sprechern (10 w, 10 m), 2–4 Sprecher je Meeting,
  ein „Kernteam“ von 6 Sprechern kommt häufiger vor. Beiträge = ganze MLS-Äußerungen (ca. 10–20 s), Pausen 0,2–1,2 s,
  Lautstärke je Beitrag auf −26 dBFS ± 3 dB normiert, leises Rauschen (−60 dBFS). Keine Überlappung.
- **Diarisierung:** Cluster-Schwelle auf Meetings 1–7 gewählt, DER auf 8–14 berichtet (Collar ±0,25 s, NIST-Konvention).
  Referenz ohne Lesepausen (Silero-VAD auf der sauberen Einzelaufnahme, `manifests/meetings/*.vad.rttm`).
- **Wiedererkennung:** Meetings in Reihenfolge; Cluster werden per Kosinus-Ähnlichkeit gegen die Zentroiden der bisher
  bekannten Sprecher abgeglichen (Schwelle → bekannt, sonst „neu“). Nach jedem Meeting werden die Cluster mit ihrer
  wahren Identität eingetragen (simuliert die Bestätigung durch den Nutzer).
