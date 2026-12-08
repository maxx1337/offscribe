# Offscribe Benchmark – Ergebnisse (automatisch erzeugt)

Erzeugt von `run.py report`. CPU-Zahlen dieses Rechners sind nur relative Hinweise, keine Handy-Werte.

Umgebung: Intel(R) Xeon(R) Processor @ 2.10GHz, 4 Threads, Python 3.13.18, sherpa-onnx 2.0.3, onnxruntime 1.28.2

## Daten

- ASR: FLEURS de_de test 120 Äußerungen (24.5 min), MLS german test 100 Äußerungen (26.4 min, 30 Sprecher)
- Meetings: 14 synthetische Meetings (57.3 min), Sprecherpool 20 MLS-Sprecher

## ASR

WER/CER nach gemeinsamer Normalisierung (Kleinschreibung, ohne Satzzeichen, Zahlen als Wörter, ß→ss). RTF = Rechenzeit / Audiodauer (kleiner = schneller). Long-form = Silero-VAD + ASR auf den ersten synthetischen Meetings.

| Modell | Parameter | Größe (MB) | n | WER gesamt | 95 %-KI | WER FLEURS | WER MLS | CER | WER long-form | RTF | RTF long-form | Ladezeit (s) | Peak-RSS (MB) |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| cohere-transcribe-2-nano-int4 | 0.45 B | 480 | 220 | 4.2 % | 3.5–4.9 | 4.5 % | 3.9 % | 1.7 % | 6.9 % | 0.084 | 0.082 | 4.7 | 1463 |
| whisper-large-v3-turbo-int8 | 0.8 B | 1037 | 220 | 4.6 % | 3.9–5.3 | 5.1 % | 4.2 % | 1.7 % | 9.6 % | 0.339 | 0.344 | 3.0 | 2536 |
| fastconformer-de-large-int8 | 0.11 B | 136 | 220 | 4.6 % | 3.8–5.5 | 6.9 % | 3.1 % | 1.7 % | 6.8 % | 0.037 | 0.046 | 1.2 | 873 |
| whisper-medium-int8 | 0.77 B | 946 | 40 | 4.9 % | 3.0–7.2 | 4.9 % | – | 0.9 % | – | 1.794 | – | 10.3 | 3291 |
| canary-180m-flash-int8 | 0.18 B | 207 | 220 | 5.5 % | 4.6–6.5 | 6.3 % | 5.0 % | 2.9 % | 11.1 % | 0.153 | 0.147 | 2.5 | 973 |
| zipformer-de-kroko-streaming | ≈0.02 B (aus Dateigröße geschätzt) | 71 | 220 | 7.8 % | 6.8–8.9 | 8.7 % | 7.2 % | 2.9 % | 11.2 % | 0.062 | 0.063 | 3.4 | 417 |
| parakeet-tdt-0.6b-v3-int8 | 0.6 B | 671 | 220 | 8.5 % | 7.1–10.1 | 6.8 % | 9.7 % | 2.8 % | 14.1 % | 0.091 | 0.109 | 6.4 | 1483 |
| whisper-small-int8 | 0.24 B | 375 | 220 | 10.3 % | 9.1–11.4 | 9.3 % | 10.9 % | 3.1 % | 18.0 % | 0.449 | 0.430 | 1.9 | 1608 |

whisper-medium-int8 lief nur auf 40 Äußerungen (Rechenzeit). WER aller Modelle auf genau dieser Teilmenge: cohere-transcribe-2-nano-int4 3.9 %, whisper-large-v3-turbo-int8 4.5 %, whisper-medium-int8 4.9 %, fastconformer-de-large-int8 5.1 %, parakeet-tdt-0.6b-v3-int8 5.2 %, canary-180m-flash-int8 5.9 %, zipformer-de-kroko-streaming 6.8 %, whisper-small-int8 9.8 %

Long-form mit Kontext um die VAD-Segmente (`tools/longform_padding.py`), WER (Löschungen):

- canary-180m-flash-int8: ±0.0 s → 11.1 % (D=135), ±0.3 s → 7.2 % (D=49)
- fastconformer-de-large-int8: ±0.0 s → 6.8 % (D=40), ±0.3 s → 6.0 % (D=28)
- parakeet-tdt-0.6b-v3-int8: ±0.0 s → 14.1 % (D=85), ±0.3 s → 12.3 % (D=64)
- whisper-large-v3-turbo-int8: ±0.0 s → 9.6 % (D=46), ±0.3 s → 11.2 % (D=31)
- zipformer-de-kroko-streaming: ±0.0 s → 11.2 % (D=60), ±0.3 s → 10.8 % (D=35)
- cohere-transcribe-2-nano-int4: ±0.0 s → 6.9 % (D=29), ±0.3 s → 5.8 % (D=20)

## Diarisierung

pyannote segmentation-3.0 (int8) + Embedding-Modell + sherpa-onnx FastClustering. DER mit Collar ±0,25 s, Referenz = Sprecherbeiträge ohne Lesepausen (Silero-VAD auf der sauberen Einzelaufnahme). Cluster-Schwelle auf den Dev-Meetings (erste Hälfte) gewählt; Test = zweite Hälfte.

| Embedding | Größe (MB) | Schwelle | DER Dev | DER Test | DER Test ohne Collar | DER Test, Ref. ganze Beiträge | DER Test (Sprecherzahl bekannt) | Sprecherzahl exakt (Test) | RTF Diarisierung |
|---|---|---|---|---|---|---|---|---|---|
| 3dspeaker-campplus-zh_en-advanced | 28 | 0.8 | 3.5 % | 4.7 % | 13.4 % | 13.0 % | 2.5 % | 85.7 % | 0.117 |
| nemo-titanet-small | 40 | 0.9 | 2.8 % | 5.2 % | 13.9 % | 13.5 % | 2.9 % | 85.7 % | 0.103 |
| 3dspeaker-campplus-en-voxceleb | 30 | 0.8 | 6.2 % | 12.5 % | 21.0 % | 19.5 % | 3.3 % | 71.4 % | 0.116 |
| wespeaker-resnet34-LM-voxceleb | 27 | 0.5 | 13.9 % | 23.4 % | 31.8 % | 29.4 % | 20.4 % | 42.9 % | 0.145 |

### Sprecherverifikation und Wiedererkennung

EER: alle Paare von Referenz-Sprecherbeiträgen (ganze Beiträge bzw. 3-s-Ausschnitte). Wiedererkennung: Meetings nacheinander, Abgleich gegen die Datenbank aus den vorherigen Meetings; Genauigkeit = richtig zugeordnet oder richtig als neu erkannt. Schwelle = Mitte des Bereichs mit bester Genauigkeit.

| Embedding | EER ganz | EER 3 s | ID Oracle (Schwelle) | ID nur 3 s je Sprecher (Schwelle) | ID Pipeline | Schwelle (Bereich) Pipeline | FA / FR Pipeline | Versuche (bekannt/neu) |
|---|---|---|---|---|---|---|---|---|
| nemo-titanet-small | 0.3 % | 1.1 % | 100.0 % (0.71) | 97.5 % (0.44) | 100.0 % | 0.80 (0.72–0.88) | 0 / 0 | 25/14 |
| 3dspeaker-campplus-zh_en-advanced | 0.2 % | 1.2 % | 100.0 % (0.70) | 100.0 % (0.45) | 100.0 % | 0.81 (0.73–0.89) | 0 / 0 | 25/15 |
| 3dspeaker-campplus-en-voxceleb | 0.3 % | 2.0 % | 100.0 % (0.75) | 97.5 % (0.47) | 100.0 % | 0.74 (0.59–0.89) | 0 / 0 | 26/17 |
| wespeaker-resnet34-LM-voxceleb | 10.6 % | 23.0 % | 100.0 % (0.95) | 50.0 % (0.69) | 89.2 % | 0.94 (0.93–0.95) | 1 / 3 | 23/14 |

### Schwellen-Sweep Wiedererkennung (Pipeline)

Genauigkeit / Falschzuordnungen (FA) / fälschlich 'neu' (FR) je Schwelle.

| Embedding | 0.4 | 0.5 | 0.6 | 0.7 | 0.8 | 0.9 |
|---|---|---|---|---|---|---|
| 3dspeaker-campplus-en-voxceleb (Pipeline) | 91 % / 4 / 0 | 98 % / 1 / 0 | 100 % / 0 / 0 | 100 % / 0 / 0 | 100 % / 0 / 0 | 93 % / 0 / 3 |
| 3dspeaker-campplus-zh_en-advanced (Pipeline) | 85 % / 6 / 0 | 95 % / 2 / 0 | 98 % / 1 / 0 | 98 % / 1 / 0 | 100 % / 0 / 0 | 98 % / 0 / 1 |
| nemo-titanet-small (Pipeline) | 95 % / 2 / 0 | 97 % / 1 / 0 | 97 % / 1 / 0 | 97 % / 1 / 0 | 100 % / 0 / 0 | 95 % / 0 / 2 |
| wespeaker-resnet34-LM-voxceleb (Pipeline) | 59 % / 15 / 0 | 59 % / 15 / 0 | 59 % / 15 / 0 | 59 % / 15 / 0 | 65 % / 13 / 0 | 78 % / 7 / 1 |
| 3dspeaker-campplus-en-voxceleb (nur 3 s) | 92 % / 3 / 0 | 95 % / 0 / 2 | 88 % / 0 / 5 | 70 % / 0 / 12 | 38 % / 0 / 25 | 35 % / 0 / 26 |
| 3dspeaker-campplus-zh_en-advanced (nur 3 s) | 98 % / 1 / 0 | 98 % / 0 / 1 | 90 % / 0 / 4 | 72 % / 0 / 11 | 48 % / 0 / 21 | 40 % / 0 / 24 |
| nemo-titanet-small (nur 3 s) | 98 % / 1 / 0 | 98 % / 0 / 1 | 90 % / 0 / 4 | 72 % / 0 / 11 | 40 % / 0 / 24 | 35 % / 0 / 26 |
| wespeaker-resnet34-LM-voxceleb (nur 3 s) | 42 % / 23 / 0 | 42 % / 23 / 0 | 48 % / 21 / 0 | 48 % / 19 / 2 | 45 % / 12 / 10 | 35 % / 0 / 26 |

