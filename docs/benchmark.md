# Sprach-Benchmark (Phase 2 und 3)

Erster Vergleich von deutschen ASR-Modellen und einer Diarisierungs- und Wiedererkennungs-Pipeline,
alles mit sherpa-onnx und öffentlichen Datensätzen. Code, Anleitung und Rohdaten: [`bench/`](../bench/README.md),
automatisch erzeugte Tabellen: `bench/results/summary.md`, Rohwerte: `bench/results/**/*.json`.
Stand: 2026-12-07. Alle Zahlen stammen aus Läufen mit `bench/run.py`; nichts ist geschätzt, außer wo es dasteht.

## Kurzfassung

**Update 2026-12-08 (zweite Runde, Abschnitt unten):** Auf freier Rede und mit Hall und Nebengeräuschen ist
**Cohere Transcribe 2 Nano** (4 Bit, 480 MB, Apache-2.0, erschienen 2026-12-04) klar besser als FastConformer:
8,0 % statt 13,0 % WER, im simulierten Besprechungsraum 7,3 % statt 15,4 %, bei RTF 0,076 statt 0,028. Die App bietet
beide Modelle zur Auswahl an (E-022). Die Punkte darunter sind der Stand vom 2026-12-07.

- **ASR zuerst ausprobieren: NVIDIA FastConformer Deutsch (`stt_de_fastconformer_hybrid_large_pc`, int8, 136 MB).**
  Gleiche Gesamt-WER wie Whisper large-v3-turbo (4,6 %), aber etwa 9× schneller, ein Achtel der Größe und ein Drittel
  des Speichers, nur Deutsch (keine Sprachverwechslung), mit Groß-/Kleinschreibung und Satzzeichen. Einschränkung:
  auf MLS trainiert, deshalb ist der MLS-Wert geschönt; auf FLEURS liegt Whisper turbo vorn (5,1 % gegen 6,9 %).
- **Whisper large-v3-turbo** als Qualitätsreferenz bzw. optionaler „genauer“ Modus, falls Speicher und Laufzeit auf
  dem iPhone 14 reichen (1 GB Modell, 2,5 GB Peak-RSS hier, RTF 0,34 auf 4 x86-Kernen).
- **Parakeet-TDT-0.6b-v3 nicht als erste Wahl:** Es erkennt die Sprache selbst und lässt sich in sherpa-onnx nicht auf
  Deutsch festlegen. Bei einem Sprecher mit Akzent kam teilweise englischer Text heraus (65 % WER für diesen Sprecher),
  auch im Long-form-Test mischt es englische Wörter ein.
- **Sprecher-Embedding zuerst ausprobieren: 3D-Speaker CAM++ `zh_en` advanced (28 MB, Apache-2.0).** Beste DER auf den
  Test-Meetings (4,7 %), EER 0,2 % bzw. 1,2 % (3-s-Ausschnitte). NVIDIA TitaNet-small (40 MB, CC-BY-4.0) ist praktisch
  gleichauf und eine gute Alternative.
- **WeSpeaker ResNet34 nicht mit sherpa-onnx 2.0.3 verwenden**, ohne das Problem zu klären: Die Embeddings sind deutlich
  schlechter (EER 10,6 %), weil die Merkmale offenbar nicht mittelwertnormiert werden (Diagnose unten).
- **Echte Gespräche (CallHome Deutsch, 2026-12-08):** CAM++ zh_en liegt mit 14,0 % DER knapp hinter TitaNet small
  und ERes2Net (13,0–13,3 %, kein belastbarer Unterschied) und braucht am wenigsten Speicher: bleibt. TitaNet small
  hat die beste Verifikation (EER 1,0 % gegen 3,6 %) und ist der Kandidat für den Test mit eigenen Plaud-Aufnahmen.
- **Schwellen** (Kosinus, sherpa-onnx): Clustering 0,8 (CAM++) bzw. 0,9 (TitaNet); Wiedererkennung ca. 0,75–0,8 bei
  Clustern mit viel Sprache, aber nur ca. 0,45 bei 3 s Sprache. Die Schwelle muss also von der Sprechdauer abhängen.
  Die Werte kommen von zu einfachen synthetischen Daten und müssen mit echten Aufnahmen neu kalibriert werden.
- **Kontext um VAD-Segmente ist modellabhängig:** ±0,3 s Kontext senkt die Long-form-WER bei Canary (11,1 % → 7,2 %),
  FastConformer, Parakeet und Kroko, verschlechtert aber Whisper turbo (9,6 % → 11,2 %). Für FastConformer: mit Kontext.

## Zweite Runde: freie Rede, Besprechungsraum, neue Modelle (2026-12-08)

Anlass: Der Nutzer war mit den Transkripten von FastConformer unzufrieden. Das erste Testset ist vorgelesene Sprache
nah am Mikrofon; eine Besprechung mit dem Rekorder auf dem Tisch sieht anders aus. Daher ein zweites Testset
(`bench/offbench/conv.py`, `run.py prepare-conv`, Tabelle `bench/results/asr_conv/summary.md`):

- **VoxPopuli** (facebook/voxpopuli, de test, Revision `42f01879`, CC0): 100 Äußerungen aus Reden im EU-Parlament
  (15,6 min), überwiegend frei gesprochen mit Versprechern. Einschränkung: Die NeMo-Modelle (FastConformer, Canary)
  nennen VoxPopuli in ihren Trainingsdaten (andere Aufnahmen), ihr Wert ist hier eher zu gut.
- **FLEURS im Raum:** die 120 FLEURS-Sätze des ersten Sets mit synthetischem Raum (Nachhall RT60 ≈ 0,5 s,
  frühe Reflexionen) und Hintergrund bei 15 dB SNR (rosa Rauschen wie eine Lüftung plus Gemurmel anderer MLS-Sprecher).
  Synthetisch, nur zum Vergleich der Modelle untereinander. Ein erster Versuch mit 10 dB und nur Gemurmel war zu hart
  (FastConformer 52 % WER, oft leere Ausgabe) und wurde verworfen.

Neue Kandidaten (alle mit sherpa-onnx 2.0.3 gerechnet, int8 bzw. 4 Bit; Exporte von Dritten sind markiert):

| Modell | Export | Lizenz | Größe |
|---|---|---|---|
| Cohere Transcribe 2 Nano (450 M, 2026-12-04) | Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4 @ `3091c248` (Dritte, 4 Bit von whisperian) | Apache-2.0 | 480 MB |
| Cohere Transcribe 03-2026 (2 B) | csukuangfj2/sherpa-onnx-cohere-transcribe-14-lang-int8-2026-04-01 @ `156a470c` | Apache-2.0 | 2888 MB |
| Whisper large-v3-turbo Deutsch (primeline) | MolyProduction/whisper-large-v3-turbo-german-sherpa-onnx @ `bb2ccd30` (Dritte) | Apache-2.0 | 1037 MB |
| NVIDIA Canary-1B-v2 | fussraider/canary-1b-v2-sherpa-onnx-int8 @ `4651944c` (Dritte) | CC-BY-4.0 | 1415 MB |
| Qwen3-ASR 0.6B | csukuangfj2/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25 @ `68818b23` | Apache-2.0 (nicht einzeln geprüft) | 987 MB |

| Modell | Größe (MB) | WER | 95-%-KI | WER VoxPopuli | WER im Raum | RTF | Peak-RSS (MB) |
|---|---|---|---|---|---|---|---|
| Cohere Transcribe 03-2026 (2 B) | 2888 | 7,8 % | 6,7–8,9 | 7,9 % | 7,7 % | 0,158 | 3926 |
| **Cohere Transcribe 2 Nano** | 480 | **8,0 %** | 7,0–9,1 | 8,9 % | **7,3 %** | 0,076 | 1353 |
| Whisper large-v3-turbo Deutsch | 1037 | 11,0 % | 9,7–12,3 | 10,4 % | 11,6 % | 0,280 | 2035 |
| Canary-180m-flash | 207 | 11,8 % | 10,4–13,3 | 9,6 % | 13,7 % | 0,114 | 931 |
| Canary-1B-v2 | 1415 | 12,5 % | 10,8–14,3 | 9,9 % | 14,8 % | 0,340 | 2788 |
| Whisper large-v3-turbo | 1037 | 13,0 % | 11,1–14,9 | 13,9 % | 12,1 % | 0,244 | 2487 |
| FastConformer DE (bisher in der App) | 136 | 13,0 % | 11,5–14,6 | 10,3 % | 15,4 % | 0,028 | 788 |
| Qwen3-ASR 0.6B | 987 | 20,2 % | 18,0–22,7 | 16,9 % | 23,1 % | 0,278 | 3241 |
| Parakeet-TDT-0.6b-v3 | 671 | 21,3 % | 18,5–24,5 | 11,4 % | 29,9 % | 0,072 | 1465 |

Cohere Transcribe 2 Nano auf dem ersten Set: 4,2 % WER (KI 3,5–4,9; FLEURS 4,5 %, MLS 3,9 %), long-form 6,9 % ohne
und **5,8 % mit ±0,3 s Kontext** (FastConformer 6,0 %), RTF 0,084, Peak-RSS 1463 MB.

Bewertung:

- **Cohere Transcribe 2 Nano ist der neue Favorit.** Im Raum halbiert es die Fehler gegenüber FastConformer, auf
  freier Rede und vorgelesener Sprache ist es mindestens gleich gut. Es ist ~3× langsamer als FastConformer, aber
  ~4× schneller als Whisper turbo, und braucht ein Drittel des Speichers des großen Cohere-Modells bei fast gleicher WER.
  Es schreibt „ß“ (57 bei 55 in der Referenz), Satzzeichen und Großschreibung, keine leeren Ausgaben.
- **Einschränkungen:** Die 4-Bit-Gewichte stammen nicht von Cohere, sondern von Dritten (whisperian, neu veröffentlicht
  von melser, für sherpa-onnx angeordnet von Sporer, laut NOTICE ohne Änderung der Gewichte); gemessen ist genau dieser
  Export (Hashes fest). Es braucht sherpa-onnx mit `cohere_transcribe` und den onnxruntime-Operator `MatMulNBits`:
  mit 1.13.4 (Python) geprüft, nicht mit 1.12.21. Am Handy unbestätigt (Zeit, Speicher, iOS-onnxruntime).
- **Erste Messung am Handy (Nutzer, 2026-12-09):** iPhone 14 (iPhone14,7), iOS 27.2.1, 4 Threads, 6:12 min
  eigene Aufnahme: Modell laden 3,4 s, RTF 0,079 (so schnell wie auf der VM), Peak-RSS 1352 MB. Dass Cohere Nano lief,
  ist aus dem Speicher geschlossen (unbestätigt; die Messung nennt das Modell bisher nicht). Sprechererkennung zusätzlich
  30,4 s, 7 Sprecher erkannt (tatsächliche Zahl offen). Textqualität noch nicht bewertet.
- **Whisper turbo Deutsch** ist zweitbestes kleines Modell, aber doppelt so groß und ~4× langsamer als Nano und
  schreibt fast immer „ss“ statt „ß“ (7 von 55). Nicht in die App übernommen.
- **Canary-1B-v2** bringt gegenüber Canary-180m nichts und läuft erst ab sherpa-onnx 1.13.x. **Qwen3-ASR** und
  **Parakeet v3** (eigene Spracherkennung, mischt Englisch ein) fallen deutlich ab.
- Nicht gemessen: NVIDIA Nemotron 3.5 ASR Streaming (laut einer Community-Seite ~10 % WER auf FLEURS de, unbestätigt),
  Cohere Transcribe 2 (groß, 2026-12-04; nur das Vorgängermodell gerechnet).
- Weiterhin offen: echte eigene Aufnahmen mit dem Plaud. VoxPopuli und der synthetische Raum sind nur Näherungen.

## Aufbau

- Rechner: Linux-VM, Intel Xeon @ 2,1 GHz, 4 Kerne, 15 GB RAM, keine GPU. Python 3.13, sherpa-onnx 2.0.3
  (onnxruntime 1.28.2), `num_threads=4`, alle Modelle int8 wo verfügbar.
- RTF = Rechenzeit / Audiodauer (kleiner ist schneller), gemessen pro Äußerung nach einem Aufwärmlauf.
  Peak-RSS = `ru_maxrss` des Unterprozesses pro Modell (Modell + onnxruntime + Python).
- **Die CPU-Zahlen sind nur eine relative Einordnung, keine Handy-Werte.** iPhone 14 (A15, 2 Leistungs- und
  4 Effizienzkerne, 6 GB RAM) und Android-Geräte haben ARM-Kerne, andere Speicherbandbreite und optional CoreML/NNAPI,
  das hier nicht getestet wurde. Auf derselben VM liefen zeitweise andere Prozesse (Gradle-Daemon), die Zeiten
  schwanken deshalb um einige Prozent.

## Datensätze

| Datensatz | Teil | Revision (HF-Commit) | Lizenz | Verwendung |
|---|---|---|---|---|
| [google/fleurs](https://huggingface.co/datasets/google/fleurs) | `de_de` test | `70bb2e84b976b7e960aa89f1c648e09c59f894dd` | CC-BY-4.0 | 120 Sätze (24,5 min), je Satz eine zufällige Aufnahme |
| [facebook/multilingual_librispeech](https://huggingface.co/datasets/facebook/multilingual_librispeech) | `german` test | `2e83e61823b4c47dcbcb1980bb88601274127609` | CC-BY-4.0 | 100 Äußerungen (26,4 min, alle 30 Test-Sprecher) für ASR; 14 synthetische Meetings |

Auswahl mit festem Seed (`20261206`), nur Äußerungen ≤ 28 s. Die Liste steht in `bench/manifests/asr.jsonl`.

**Synthetische Meetings:** Echte deutsche Mehrsprecher-Gespräche mit freier Lizenz und Sprecher-IDs habe ich auf
Hugging Face nicht gefunden; v1 nutzt deshalb synthetische Meetings. 14 Meetings à 2,8–5 min (57 min gesamt) aus
20 MLS-Test-Sprechern (10 w, 10 m), 2–4 Sprecher je Meeting, 6 Sprecher eines „Kernteams“ kommen öfter vor.
Beiträge sind ganze MLS-Äußerungen (meist 10–20 s), dazwischen 0,2–1,2 s Pause, Pegel je Beitrag −26 dBFS ± 3 dB,
leises Rauschen. 16 Erstauftritte und 26 Wiederauftritte von Sprechern. Referenz im RTTM-Format
(`bench/manifests/meetings/`), einmal als ganze Beiträge und einmal ohne Lesepausen (Silero-VAD auf der sauberen
Einzelaufnahme, `*.vad.rttm`). Die DER wird gegen die zweite Variante gerechnet, weil MLS-Äußerungen ~19 % Lesepausen
enthalten, die sonst als „verpasste Sprache“ zählen würden.

## Modelle

| Modell (sherpa-onnx-Export) | Upstream | Lizenz | Größe int8 |
|---|---|---|---|
| FastConformer DE hybrid large (Transducer) | nvidia/stt_de_fastconformer_hybrid_large_pc | CC-BY-4.0 | 136 MB |
| Parakeet-TDT-0.6b-v3 | nvidia/parakeet-tdt-0.6b-v3 | CC-BY-4.0 | 671 MB |
| Canary-180m-flash (en/de/es/fr) | nvidia/canary-180m-flash | CC-BY-4.0 | 207 MB |
| Whisper large-v3-turbo | openai/whisper-large-v3-turbo | MIT | 1037 MB |
| Whisper medium | openai/whisper-medium | Apache-2.0 laut HF-Karte (OpenAI-Repo: MIT) | 946 MB |
| Whisper small | openai/whisper-small | Apache-2.0 laut HF-Karte (OpenAI-Repo: MIT) | 375 MB |
| Kroko Zipformer DE (Streaming, fp32) | Banafo/Kroko-ASR | CC-BY-SA (Community-Modell, Version nicht genannt) | 71 MB |
| Silero VAD | snakers4/silero-vad | MIT | 2 MB |
| pyannote segmentation-3.0 (int8) | pyannote/segmentation-3.0 | MIT | 1,5 MB |
| 3D-Speaker CAM++ zh_en advanced | 3D-Speaker (ModelScope) | Apache-2.0 (nicht an der Quelle geprüft) | 28 MB |
| 3D-Speaker CAM++ en VoxCeleb | 3D-Speaker (ModelScope) | Apache-2.0 (nicht an der Quelle geprüft) | 30 MB |
| WeSpeaker ResNet34-LM VoxCeleb | Wespeaker/wespeaker-voxceleb-resnet34-LM | CC-BY-4.0 | 27 MB |
| NVIDIA TitaNet-small | NeMo titanet_small | CC-BY-4.0 (nur titanet_large auf HF geprüft) | 40 MB |

Alle Dateien kommen aus den Hugging-Face-Spiegeln von sherpa-onnx (`csukuangfj/*`), Commits in
`bench/offbench/config.py`. Gesperrte Modelle: Das Original `pyannote/segmentation-3.0` ist auf HF zustimmungspflichtig
(gated); der sherpa-onnx-Export ist frei und enthält die MIT-Lizenz. Sonst wurde nichts wegen Sperre ausgelassen.
CC-BY verlangt einen Namensnachweis (z. B. in `THIRD_PARTY_NOTICES.md`), CC-BY-SA beim Kroko-Modell zusätzlich
Weitergabe unter gleicher Lizenz, falls das Modell verteilt wird.

## Ergebnisse ASR

WER nach gemeinsamer Normalisierung (Kleinschreibung, ohne Satzzeichen, Zahlen als Wörter, ß → ss);
KI = 95-%-Bootstrap-Intervall über Äußerungen. Long-form = Silero-VAD + ASR auf den ersten 4 Meetings (19 min),
Segmente ohne Kontext.

| Modell | Größe (MB) | WER | 95-%-KI | WER FLEURS | WER MLS | WER long-form | RTF | Peak-RSS (MB) |
|---|---|---|---|---|---|---|---|---|
| FastConformer DE | 136 | 4,6 % | 3,8–5,5 | 6,9 % | 3,1 %¹ | 6,8 % | 0,037 | 873 |
| Whisper large-v3-turbo | 1037 | 4,6 % | 3,9–5,3 | 5,1 % | 4,2 % | 9,6 % | 0,339 | 2536 |
| Canary-180m-flash | 207 | 5,5 % | 4,6–6,5 | 6,3 % | 5,0 %¹ | 11,1 % | 0,153 | 973 |
| Kroko Zipformer DE (Streaming) | 71 | 7,8 % | 6,8–8,9 | 8,7 % | 7,2 % | 11,2 % | 0,062 | 417 |
| Parakeet-TDT-0.6b-v3 | 671 | 8,5 % | 7,1–10,1 | 6,8 % | 9,7 % | 14,1 % | 0,091 | 1483 |
| Whisper small | 375 | 10,3 % | 9,1–11,4 | 9,3 % | 10,9 % | 18,0 % | 0,449 | 1608 |
| Whisper medium² | 946 | 4,9 %² | – | 4,9 %² | – | – | 1,794 | 3291 |

¹ Laut Modellkarte mit 1500 h MLS-Deutsch (Train) trainiert. Test-Sprecher sind andere, aber Domäne und
Transkriptionsstil sind bekannt; der MLS-Wert ist für diese Modelle zu optimistisch. FLEURS ist der fairere Vergleich.
² Wegen RTF 1,8 nur auf den ersten 40 FLEURS-Sätzen gemessen. Auf denselben 40 Sätzen: turbo 4,5 %, medium 4,9 %,
FastConformer 5,1 %, Parakeet 5,2 %, Canary 5,9 %, Kroko 6,8 %, small 9,8 %.

Beobachtungen:

- **Parakeet v3 und Sprache:** Der Sprecher MLS 3588 (Akzent) bekam 65 % WER, die Ausgabe ist teils Englisch
  („Ferna the Absonderum des Capitanimo …“). Ohne diesen Sprecher liegt Parakeet auf MLS bei 8,0 %. Auch im
  Long-form-Test tauchen englische Wörter auf („by the Hand“, „Unless in this stunde“). Whisper (Sprache fest `de`)
  und FastConformer hatten bei diesem Sprecher 6 %.
- **Kontext um VAD-Segmente:** Silero schneidet knapp am Sprechbeginn. Canary verschluckt dann oft das erste Wort.
  Mit ±0,3 s Kontext aus der Aufnahme (Experiment `bench/tools/longform_padding.py`): Canary 11,1 % → 7,2 %,
  FastConformer 6,8 % → 6,0 %, Parakeet 14,1 % → 12,3 %, Kroko 11,2 % → 10,8 %. Whisper turbo wird dagegen
  schlechter (9,6 % → 11,2 %, mehr Ersetzungen; vermutlich Wortreste des Nachbarsegments). Der Kontext muss also
  je Modell eingestellt werden.
- **Whisper:** sherpa-onnx begrenzt die Ausgabe auf 6 Token pro Sekunde Audio (Schutz gegen Halluzinationen). Das
  hat keine der 220 Äußerungen, aber 12 von 114 Long-form-Segmenten (turbo) bzw. 5 (small) abgeschnitten. Whisper-Fenster sind 30 s, längere Segmente
  müssen geteilt werden (VAD maximal 20 s).
- Die Long-form-WER ist insgesamt höher als pro Äußerung, auch weil die MLS-Referenzen an den Rändern nicht immer
  genau zum Audio passen. Sie taugt nur für den Vergleich der Modelle untereinander.

## Ergebnisse Diarisierung und Wiedererkennung

Pipeline: pyannote segmentation-3.0 (int8) → Embedding → sherpa-onnx FastClustering (Schwellen 0,4–0,95).
Die Cluster-Schwelle wurde auf Meetings 1–7 (Dev) gewählt, berichtet wird auf Meetings 8–14 (Test).
DER mit Collar ±0,25 s (NIST-Konvention, eigene Implementierung, gegen pyannote.metrics geprüft).

| Embedding | Größe | Schwelle | DER Dev | DER Test | DER Test ohne Collar | DER Test, Sprecherzahl vorgegeben | Sprecherzahl richtig (Test) | RTF |
|---|---|---|---|---|---|---|---|---|
| 3D-Speaker CAM++ zh_en advanced | 28 MB | 0,8 | 3,5 % | 4,7 % | 13,4 % | 2,5 % | 6 von 7 | 0,117 |
| NVIDIA TitaNet-small | 40 MB | 0,9 | 2,8 % | 5,2 % | 13,9 % | 2,9 % | 6 von 7 | 0,103 |
| 3D-Speaker CAM++ en VoxCeleb | 30 MB | 0,8 | 6,2 % | 12,5 % | 21,0 % | 3,3 % | 5 von 7 | 0,116 |
| WeSpeaker ResNet34-LM | 27 MB | 0,5 | 13,9 % | 23,4 % | 31,8 % | 20,4 % | 3 von 7 | 0,145 |

Die DER reagiert stark auf die Cluster-Schwelle (CAM++ Test: 0,7 → 5,8 %, 0,8 → 4,7 %, 0,9 → 13,6 %). Ohne Collar
ist die DER etwa 9 Prozentpunkte höher, das sind überwiegend Grenzabweichungen zwischen pyannote und der
Silero-Referenz. Die Diarisierung ist mit RTF ~0,1 auf 4 Kernen teurer als FastConformer-ASR; der größte Teil ist
die Embedding-Berechnung für überlappende 10-s-Fenster.

**Wiedererkennung über Meetings:** Meetings werden der Reihe nach verarbeitet. Jeder Cluster wird per Kosinus mit den
Zentroiden der bisher bekannten Sprecher verglichen (≥ Schwelle → dieser Sprecher, sonst „neu“). Danach werden die
Cluster mit ihrer echten Identität eingetragen (simuliert die Bestätigung durch den Nutzer). „Oracle“ = Cluster aus
der Referenz, „nur 3 s“ = je Sprecher und Meeting nur 3 s Sprache, „Pipeline“ = Cluster aus der Diarisierung.
40–43 Entscheidungen je Modell (Meetings 2–14).

| Embedding | EER ganze Beiträge | EER 3 s | Genauigkeit Oracle | Genauigkeit nur 3 s (Schwelle) | Genauigkeit Pipeline | Schwellenbereich Pipeline |
|---|---|---|---|---|---|---|
| CAM++ zh_en advanced | 0,2 % | 1,2 % | 100 % | 100 % (0,41–0,49) | 100 % | 0,73–0,89 |
| TitaNet-small | 0,3 % | 1,1 % | 100 % | 97,5 % (0,40–0,50) | 100 % | 0,72–0,88 |
| CAM++ en VoxCeleb | 0,3 % | 2,0 % | 100 % | 97,5 % (0,43–0,49) | 100 % | 0,59–0,89 |
| WeSpeaker ResNet34-LM | 10,6 % | 23,0 % | 100 % | 50 % | 89 % | 0,93–0,95 |

Mit CAM++ zh_en ordnet die Pipeline bei Schwelle 0,8 alle Sprecher richtig zu. Unterhalb von ~0,75 kommt es zu
Falschzuordnungen (bei 0,5: 2 von 40, bei 0,4: 6 von 40), oberhalb wird mehr Sprechern fälschlich „neu“ gegeben.
Bei nur 3 s Sprache liegen die Ähnlichkeiten viel niedriger: bei Schwelle 0,6 wären 4 von 25 bekannten Sprechern
als neu eingestuft worden. Folgerung für die App: Schwelle abhängig von der Sprechdauer des Clusters, kurze Cluster
(< ~10 s) nur vorschlagen, nicht automatisch zuordnen, und Zuordnungen immer bestätigen lassen (Roadmap Phase 3).

**WeSpeaker-Diagnose** (`bench/tools/check_wespeaker_cmn.py`, 120 Beiträge): EER mit sherpa-onnx 8,6 %, mit
onnxruntime + Kaldi-Fbank ohne Mittelwertnormierung 5,6 %, mit Mittelwertnormierung pro Äußerung 0,02 %. Das Modell
ist also gut, aber sherpa-onnx 2.0.3 bereitet die Merkmale für diesen Export offenbar anders vor als das
WeSpeaker-Rezept. Ob das ein sherpa-onnx-Fehler oder eine Eigenschaft dieses Exports ist, ist nicht geklärt.

## Ergebnisse echte Gespräche: CallHome Deutsch

Werkzeug und Datenformat: [`docs/sprecher-benchmark.md`](sprecher-benchmark.md), vollständige Tabellen:
`bench/results/real/callhome_de/summary.md`. Stand: 2026-12-08.

**Daten:** 8 echte deutsche Telefongespräche aus TalkBank CallHome (CC-BY-NC-SA-4.0), je Minute 3–9, zusammen 48 min,
16 Sprecher, mit Überlappung und Spontansprache. Die Referenz kommt aus den getrennten Telefonkanälen (Silero VAD je
Kanal, nicht von Hand). DER mit Collar ±0,25 s, Überlappung zählt mit; Cluster-Schwelle 2-fach kreuzvalidiert
(Sweep 0,5–0,95). App-Modus mit Stücken à 180 s statt 600 s, damit das Zusammenführen überhaupt greift (strenger als
in der App). RTF und Speicher: 6 min Audio, 4 Threads, eigener Prozess.

| Embedding (Segmentierung pyannote 3.0) | Größe | DER (CV) | Verwechslung¹ | DER in Stücken¹ | EER | RTF | Speicher |
|---|---|---|---|---|---|---|---|
| NeMo TitaNet small | 40 MB | 13,0 % | 3,9 % | 14,9 % | **1,0 %** | 0,073 | 321 MB |
| 3D-Speaker ERes2Net VoxCeleb | 26 MB | 13,1 % | 4,0 % | 14,3 % | 2,5 % | 0,114 | 324 MB |
| 3D-Speaker ERes2Net base 200k | 40 MB | 13,3 % | 4,4 % | 15,9 % | 2,4 % | 0,107 | 346 MB |
| **3D-Speaker CAM++ zh_en advanced (App)** | 28 MB | 14,0 % | 4,8 % | 16,4 % | 3,6 % | 0,075 | **180 MB** |
| NeMo TitaNet large | 101 MB | 15,7 % | 4,9 % | 15,7 % | 0,8 % | 0,126 | 377 MB |
| 3D-Speaker ERes2NetV2 | 71 MB | 18,0 % | 5,5 % | 14,6 % | 2,3 % | 0,203 | 595 MB |
| 3D-Speaker CAM++ VoxCeleb | 30 MB | 18,8 % | 5,9 % | 15,7 % | 2,2 % | 0,084 | 183 MB |
| NeMo SpeakerNet | 23 MB | 22,2 % | 8,4 % | 18,9 % | 8,6 % | 0,051 | 128 MB |
| 3D-Speaker CAM++ zh-cn common | 28 MB | 23,0 % | 7,6 % | 16,3 % | 5,5 % | 0,075 | 180 MB |
| WeSpeaker ResNet34-LM | 27 MB | 23,3 % | 14,6 % | 23,9 % | 18,3 % | 0,091 | 186 MB |
| WeSpeaker CAM++-LM | 29 MB | 34,5 % | 22,2 % | 32,8 % | 22,4 % | 0,074 | 183 MB |

¹ bei der besten Schwelle über alle Gespräche.

Segmentierung Reverb v1 statt pyannote: mit TitaNet small 13,2 % (Verwechslung nur 1,6 %, dafür mehr Fehlalarm),
mit CAM++ 20,4 %. Reverb ist nur nicht kommerziell lizenziert und kommt deshalb nicht in Frage.

Bewertung:

- **Die besten vier liegen innerhalb von 1 Prozentpunkt** (13,0–14,0 %). Bei 8 Gesprächen ist das kein belastbarer
  Unterschied; je Gespräch schwanken die Werte um mehrere Punkte. Der Großteil der DER ist bei allen gleich:
  ~3 % verpasste Sprache und ~6 % Fehlalarm kommen von der Segmentierung bzw. der VAD-Referenz, nicht vom Embedding.
- **CAM++ zh_en bleibt eine vernünftige Wahl:** knapp hinter der Spitze, aber mit Abstand am wenigsten Speicher
  (180 MB gegenüber 320–600 MB). Größere Modelle (TitaNet large, ERes2NetV2) bringen nichts.
- **TitaNet small ist der Kandidat für eigene Aufnahmen:** gleiche DER, schnellste Rechnung und die beste Verifikation
  unter den kleinen Modellen (EER 1,0 % gegen 3,6 %). Die EER zählt für die Wiedererkennung über Aufnahmen, die
  CallHome nicht messen kann. Kosten: +140 MB Spitzen-Speicher, Clustering-Schwelle 0,9–0,95 statt 0,7–0,8, und die
  Schwellen von `RecognitionPolicy` müssten neu bestimmt werden. Manche lange Abschnitte lösen in diesem Export
  einen onnxruntime-Fehler aus; der Benchmark teilt sie dann in 10-s-Stücke (die App müsste das auch tun).
- **WeSpeaker scheidet aus** (gleiches Vorverarbeitungsproblem wie oben), SpeakerNet und CAM++ zh-cn sind deutlich
  schlechter.
- **Zusammenführen über Stücke** (Regel der App, PR 11) kostet bei 3-min-Stücken 0–2,6 Punkte DER, die Sprecherzahl
  bleibt bei CAM++ in allen 8 Gesprächen richtig. Bei 10-min-Stücken in der App ist der Effekt kleiner (unbestätigt).
- Sprecherverwechslung, die Größe, auf die das Embedding wirkt, liegt bei 4–5 %. Auf Telefon mit nur zwei Seiten
  ist das die leichte Variante; in einem Raum mit 4–6 Personen und einem Mikrofon wird sie höher sein.

## Zu viele Sprecher im Raum (2026-12-09)

Anlass: Am iPhone fand die App in 6 min Besprechung mit 4 Personen 7 Sprecher. Skript `bench/offbench/diarize_room.py`,
Ergebnisse `bench/results/diarization/room.json` und `room_rules.txt`. Pipeline wie in der App (pyannote
segmentation-3.0, CAM++ zh_en, FastClustering, Cluster-Embedding wie `ClusterEmbedding`), sherpa-onnx 2.0.3.

**Raum-Variante der 14 synthetischen Meetings:** jeder Sprecher mit eigener Raumimpulsantwort (RT60 0,5 s, Abstand über
das Verhältnis Direktschall zu Nachhall 0,3–1,0), Pegel ±6 dB, rosa Rauschen und Gemurmel bei 15 dB SNR (wie das
ASR-Raum-Set). Gegenprobe: CallHome Deutsch (8 echte Telefonate, je 2 Personen, siehe unten).

| Schwelle 0,8, danach | Sauber DER | zu viel / zu wenig | Raum DER | zu viel / zu wenig | CallHome DER | zu viel / zu wenig |
|---|---|---|---|---|---|---|
| nichts (bisher) | 4,1 % | 1 / 1 | 16,0 % | 12 / 0 | 19,4 % | 0 / 3 |
| Zusammenlegen ab Kosinus 0,6 | 3,8 % | 0 / 1 | 11,4 % | 5 / 0 | 27,4 % | 0 / 6 |
| Zusammenlegen nach `RecognitionPolicy` (App) | 3,8 % | 0 / 1 | 15,1 % | 9 / 0 | 19,4 % | 0 / 3 |
| nur kleine Sprecher (< 30 s) ab 0,5 | 3,8 % | 0 / 1 | 12,9 % | 6 / 0 | 19,4 % | 0 / 3 |

- Im Raum zerfallen Sprecher wie am iPhone (12 zu viel in 14 Meetings). Eine andere Cluster-Schwelle löst das nicht:
  0,9 lässt im Raum noch 6 zu viel und auf sauberen Meetings 4 fehlen (`room.json`).
- Eine feste Schwelle 0,6 wäre im Raum am besten (auf den Meetings 1–7 gewählt; auf 8–14 DER 13,1 → 11,3 %), legt aber
  in 6 von 8 echten Telefonaten beide Personen zusammen: Im selben Kanal sind sich die Embeddings verschiedener
  Menschen oft ähnlicher als im synthetischen Raum, wo jeder Sprecher aus einer anderen Hörbuch-Aufnahme stammt.
- Die App nimmt deshalb die Regel von `RecognitionPolicy` (dauerabhängig, 0,45 bei 3 s bis 0,8 ab 30 s), die schon
  zwischen 10-min-Stücken galt: kleiner Gewinn, kein Schaden auf CallHome. „Nur kleine Sprecher“ wäre im Raum
  besser, ist aber auf CallHome kaum prüfbar (dort sprechen 15 von 16 Personen über 90 s, eine 30 s) und würde eine leise Person mit wenig
  Sprache leicht einer anderen zuschlagen. Den Rest erledigt der Nutzer von Hand (Sprecherzahl, E-023).

## Sprechertrennung: community-1 (2026-12-10)

Frage: Was nutzen die Großen, und hilft es uns? Geprüft mit `bench/offbench/diarize_room.py` (Befehle `hybrid` und
`score`), `bench/tools/diarize_pyannote.py`, `bench/tools/export_community1_segmentation.py`; Ergebnisse
`bench/results/diarization/hybrid.txt` und `hyp_community1.json`. Daten wie im Abschnitt davor (sauber, Raum, CallHome).

**Kandidaten:**

- **pyannote speaker-diarization-community-1** (pyannote.audio 4.2, CC BY 4.0): Segmentierung (PyanNet), WeSpeaker
  ResNet34, PLDA und VBx-Clustering. Quelle: `pyannote-community/speaker-diarization-community-1`, Revision
  `8a527374`, Dateien gleich dem gesperrten Original (SHA-256 verglichen). Die volle Pipeline braucht PyTorch; auf der
  CPU der Sandbox RTF 0,8–3,3 (pro Aufnahme, Log), für das Handy so nicht brauchbar. Für iOS gibt es CoreML-Umsetzungen
  (FluidAudio), für Android nur lose ONNX-Teile; sherpa-onnx kennt kein VBx. Lauf abgebrochen nach 2 sauberen und
  10 Raum-Meetings: sauber 1,0 % (2 Aufnahmen), Raum 14,4 % mit 6 zu viel (10 Aufnahmen). Auf den Raum-Meetings nicht
  besser als die Lösung unten.
- **DiariZen** (BUT-FIT, WavLM + pyannote): in Studien das beste offene System, aber Gewichte CC BY-NC 4.0 (nicht
  kommerziell). Für die App nicht nutzbar, deshalb nicht gemessen (Skript `bench/tools/diarize_diarizen.py` liegt bereit).
- **NVIDIA Sortformer:** höchstens 4 Sprecher, nicht geprüft.

**Lösung für die App:** nur die Segmentierung von community-1 nehmen, selbst nach ONNX exportiert (fp32, 5,9 MB, mit den
Metadaten, die sherpa-onnx erwartet), sonst alles wie bisher (CAM++ zh_en, FastClustering, Zusammenlegen nach
`RecognitionPolicy`). Dazu neu: Sprecher mit weniger als 10 s Sprache gehen an den ähnlichsten größeren Sprecher
(wie pyannotes Mindestgröße eines Clusters).

| Variante | Sauber DER | zu viel / zu wenig | Raum DER | zu viel / zu wenig | CallHome DER | zu viel / zu wenig |
|---|---|---|---|---|---|---|
| bisher: segmentation-3.0 int8, Schwelle 0,8, Zusammenlegen | 3,8 % | 0 / 1 | 15,1 % | 9 / 0 | 19,4 % | 0 / 3 |
| community-1-Segmentierung, 0,75, nur Zusammenlegen | 3,1 % | 1 / 0 | 8,7 % | 19 / 0 | 8,9 % | 0 / 1 |
| **community-1-Segmentierung, 0,75, Zusammenlegen + kleine anschließen (App)** | **3,1 %** | **1 / 0** | **8,3 %** | **2 / 0** | **8,9 %** | **0 / 1** |
| dasselbe mit Schwelle 0,7 | 4,7 % | 2 / 0 | 8,3 % | 2 / 0 | 9,0 % | 1 / 1 |
| dasselbe mit Schwelle 0,8 | 2,3 % | 0 / 0 | 7,6 % | 1 / 0 | 15,5 % | 0 / 4 |
| dasselbe mit Schwelle 0,9 | 4,9 % | 0 / 4 | 6,5 % | 1 / 0 | 20,2 % | 0 / 5 |
| dasselbe, int8 quantisiert, Schwelle 0,7 | 6,3 % | | 14,9 % | | 15,4 % | |
| kleine erst unter 20 s anschließen (0,75) | 5,2 % | 1 / 4 | 10,4 % | 2 / 4 | 8,9 % | 0 / 1 |

- Die neue Segmentierung bringt den größten Teil: Raum 15 → 8 %, Telefonate 19 → 9 %. Mit 0,8 zerfallen im Raum zwar
  weniger Sprecher, aber in den Telefonaten fehlen 4 Personen; 0,75 ist der Kompromiss.
- Ohne „kleine anschließen“ hat der Raum mit der neuen Segmentierung 19 Sprecher zu viel, mit 2. Unter 20 s gehen
  echte Personen verloren (4 fehlen), 10 s nicht.
- int8 verliert viel (Raum 8,3 → 14,9 %), deshalb fp32. Größe 1,5 → 5,9 MB.
- Auf CallHome macht das Zusammenlegen nach `RecognitionPolicy` mit der neuen Segmentierung etwas schlechter
  (7,1 → 8,9 %, 1 Person fehlt), im Raum viel besser (19 → 2 zu viel bei 8,3 %). Behalten.
- **Ehrlich:** Schwelle und 10 s sind auf denselben Daten gewählt, auf denen sie berichtet werden. Die Rechenzeit der
  größeren Segmentierung am Handy ist nicht gemessen (Stichprobe am Gerät offen).

## Rauschunterdrückung für Aufnahmen mit dem Handy (2026-12-11)

Frage: Hilft der eigene Filter der App (`AudioEnhancer`, E-031: Hochpass 80 Hz, spektrale Rauschunterdrückung,
Pegel) der Transkription und schadet er der Sprechererkennung? Skripte `bench/tools/denoise_eval.py` (numpy-Nachbau,
gleiche Ausgabe wie der Kotlin-Code, geprüft auf drei Dateien) und `bench/tools/denoise_speakers.py`, Ergebnisse in
`bench/results/denoise/`. Synthetisch, nur zum Vergleichen der Varianten.

**Transkription** (FastConformer DE, WER in %, 120 FLEURS-Sätze je Lage):

| Lage | ohne Filter | Filter −6 dB (App) | Filter −12 dB | −12 dB ohne Pegel | RNNoise |
|---|---|---|---|---|---|
| sauber, nah am Mikrofon | 6,9 | 6,7 | 6,7 | 7,0 | 7,3 |
| Raum mit Gemurmel, 15 dB (Raum-Set) | 15,4 | 15,5 | 17,5 | 17,1 | 80,4 |
| Lüftung (rosa Rauschen), 5 dB | 23,1 | 21,6 | 22,5 | 22,1 | 31,1 |
| weit weg, Nachhall, Lüftung 0 dB, −46 dBFS | 60,0 | 56,1 | 57,4 | 56,6 | 70,2 |

**Sprechererkennung** (CAM++, 100 MLS-Äußerungen, 30 Sprecher; Stimmabdruck aus sauberer Aufnahme, Test im Raum
mit Lüftung bei 5 dB): EER ohne Filter 2,0 %, mit −6 dB 2,0 %, mit −12 dB 4,0 % (auch wenn beide Seiten gefiltert
sind). Mittlere Ähnlichkeit gleicher Sprecher 0,70 → 0,66 (−6 dB) bzw. 0,61 (−12 dB).

**Bewertung:** Die Sprachmodelle sind schon robust gegen Rauschen; ein Filter verbessert die Erkennung nur bei
starkem gleichmäßigem Rauschen (bis 7 % weniger Fehler) und kann sie bei Gemurmel verschlechtern. Mit −6 dB ist der
Filter in keiner Lage schlechter als ohne und lässt die Sprechererkennung unverändert; −12 dB kostet bei Gemurmel und
bei den Stimmabdrücken. Hörbar ist der Gewinn vor allem beim Abhören (Lüftung, Brummen leiser, leise Stimmen lauter).
RNNoise (48 kHz, über pyrnnoise) war in jeder Lage schlechter, im Raum-Set unbrauchbar (unterdrückt Sprache im
Gemurmel). Am echten Handy ungeprüft.

## Einschränkungen

- **Synthetische Meetings sind viel zu leicht:** vorgelesene Hörbuch-Sprache, lange Beiträge (10–20 s), keine
  Überlappung, kein Raumhall, kein Nebengeräusch. Jeder LibriVox-Sprecher hat sein eigenes Mikrofon und seinen
  eigenen Raum; der Kanal verrät also den Sprecher mit. Echte Plaud-Aufnahmen (ein Mikrofon, alle im selben Raum,
  Zwischenrufe, Überlappung) werden deutlich höhere DER und mehr Verwechslungen haben. Die 100-%-Werte bei der
  Wiedererkennung sagen nur, dass die Pipeline grundsätzlich funktioniert.
- Kleine Stichproben: 220 Äußerungen, 14 Meetings, 40 Wiedererkennungs-Entscheidungen. Unterschiede unter ~1
  Prozentpunkt WER sind nicht belastbar (siehe Konfidenzintervalle).
- Die Schwellen für die Wiedererkennung wurden auf denselben Daten bestimmt, auf denen sie berichtet werden.
- ASR-Testdaten sind vorgelesene Sprache (FLEURS: Wikipedia-Sätze, MLS: Hörbücher), keine Gespräche.
- CPU-Zeiten auf x86 statt ARM, kein CoreML/NNAPI, keine Akkumessung.

## Nächste Schritte

1. FastConformer DE und CAM++ zh_en (plus pyannote segmentation, Silero VAD) auf iPhone 14 und einem Android-Mittelklasse-
   gerät messen: RTF, Speicher, Akku, Wärme bei 60 min Audio.
2. Whisper large-v3-turbo auf dem iPhone 14 prüfen (Speicherlimit der App).
3. Eine kleine eigene Testmenge mit echten Plaud-Aufnahmen (mit Einwilligung, nur lokal, nicht ins Repo) anlegen und
   Schwellen dort neu kalibrieren; CAM++ zh_en gegen TitaNet small vergleichen (`docs/sprecher-benchmark.md`).
4. WeSpeaker-Vorverarbeitung in sherpa-onnx klären, falls WeSpeaker in Frage kommt.
