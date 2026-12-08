# ASR, zweites Testset: freie Rede und Besprechungsraum

Erzeugt von `run.py report-conv` aus `results/asr_conv/*.json`. Daten: `offbench/conv.py` (VoxPopuli de test, 100 Äußerungen; FLEURS-Sätze des ersten Sets mit synthetischem Raum, 120 Äußerungen).

| Modell | Größe (MB) | WER | 95-%-KI | WER VoxPopuli | WER FLEURS im Raum | RTF | Peak-RSS (MB) | „ß“ (Referenz) | leer |
|---|---|---|---|---|---|---|---|---|---|
| cohere-transcribe-int8 | 2888 | 7.8 % | 6.7–8.9 | 7.9 % | 7.7 % | 0.158 | 3926 | 53 (55) | 0 |
| cohere-transcribe-2-nano-int4 | 480 | 8.0 % | 7.0–9.1 | 8.9 % | 7.3 % | 0.076 | 1353 | 57 (55) | 0 |
| whisper-large-v3-turbo-german-int8 | 1037 | 11.0 % | 9.7–12.3 | 10.4 % | 11.6 % | 0.280 | 2035 | 7 (55) | 0 |
| canary-180m-flash-int8 | 207 | 11.8 % | 10.4–13.3 | 9.6 % | 13.7 % | 0.114 | 931 | 65 (55) | 0 |
| canary-1b-v2-int8 | 1415 | 12.5 % | 10.8–14.3 | 9.9 % | 14.8 % | 0.340 | 2788 | 62 (55) | 1 |
| whisper-large-v3-turbo-int8 | 1037 | 13.0 % | 11.1–14.9 | 13.9 % | 12.1 % | 0.244 | 2487 | 53 (55) | 0 |
| fastconformer-de-large-int8 | 136 | 13.0 % | 11.5–14.6 | 10.3 % | 15.4 % | 0.028 | 788 | 65 (55) | 0 |
| qwen3-asr-0.6b-int8 | 987 | 20.2 % | 18.0–22.7 | 16.9 % | 23.1 % | 0.278 | 3241 | 57 (55) | 0 |
| parakeet-tdt-0.6b-v3-int8 | 671 | 21.3 % | 18.5–24.5 | 11.4 % | 29.9 % | 0.072 | 1465 | 53 (55) | 3 |

Umgebung: Intel(R) Xeon(R) Processor @ 2.10GHz, 4 Threads, sherpa-onnx 2.0.3, Python 3.13.18.
