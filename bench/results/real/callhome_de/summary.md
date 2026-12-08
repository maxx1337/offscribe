# Sprechermodelle auf `callhome_de`

8 Aufnahmen, 48,0 min, 16 Sprecher. CallHome Deutsch (BrunoHays/callhome-telephony@1d5dbbc6, CC-BY-NC-SA-4.0), Ausschnitt 3–9 min, Referenz: Silero VAD je Kanal

DER mit Collar ±0,25 s, Überlappung zählt mit. **DER (CV)**: Cluster-Schwelle auf der einen Hälfte der Aufnahmen gewählt, auf der anderen gemessen (2-fach). **Beste**: beste Schwelle über alle (optimistisch). **Verw.**: Sprecherverwechslung bei bester Schwelle. **Sprecherzahl**: Anteil Aufnahmen mit richtiger Zahl. **RTF** und **Speicher**: die ersten 10 min (höchstens) der längsten Aufnahme in eigenem Prozess, Speicher = Spitzen-RSS über dem Python-Grundbedarf.

| Segmentierung | Embedding | Größe | DER (CV) | DER beste (Schwelle) | Miss | FA | Verw. | ohne Collar | Sprecherzahl vorgegeben | Sprecherzahl richtig | EER | RTF | Speicher |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| pyannote-3.0 | nemo-titanet-small | 42 MB | 13,0 % | 12,9 % (0,95) | 3,0 % | 6,1 % | 3,9 % | 24,7 % | 12,9 % | 100,0 % | 1,0 % | 0,073 | 321 MB |
| pyannote-3.0 | 3dspeaker-eres2net-en-voxceleb | 28 MB | 13,1 % | 13,1 % (0,80) | 3,0 % | 6,1 % | 4,0 % | 24,9 % | 13,1 % | 100,0 % | 2,5 % | 0,114 | 324 MB |
| reverb-v1 | nemo-titanet-small | 43 MB | 13,2 % | 12,9 % (0,95) | 3,3 % | 8,0 % | 1,6 % | 25,6 % | 12,9 % | 100,0 % | 1,0 % | 0,065 | 322 MB |
| pyannote-3.0 | 3dspeaker-eres2net-base-200k | 41 MB | 13,3 % | 13,3 % (0,70) | 3,0 % | 6,0 % | 4,4 % | 25,3 % | 12,9 % | 87,5 % | 2,4 % | 0,107 | 346 MB |
| pyannote-3.0 | 3dspeaker-campplus-zh_en-advanced | 30 MB | 14,0 % | 14,0 % (0,70) | 3,0 % | 6,2 % | 4,8 % | 25,5 % | 13,9 % | 87,5 % | 3,6 % | 0,075 | 180 MB |
| pyannote-3.0 | nemo-titanet-large | 103 MB | 15,7 % | 13,9 % (0,90) | 2,9 % | 6,1 % | 4,9 % | 26,0 % | 13,3 % | 75,0 % | 0,8 % | 0,126 | 377 MB |
| pyannote-3.0 | 3dspeaker-eres2netv2-common | 73 MB | 18,0 % | 14,6 % (0,60) | 3,0 % | 6,1 % | 5,5 % | 26,2 % | 13,8 % | 75,0 % | 2,3 % | 0,203 | 595 MB |
| pyannote-3.0 | 3dspeaker-campplus-en-voxceleb | 31 MB | 18,8 % | 14,9 % (0,80) | 3,0 % | 6,0 % | 5,9 % | 26,5 % | 12,7 % | 75,0 % | 2,2 % | 0,084 | 183 MB |
| reverb-v1 | 3dspeaker-campplus-zh_en-advanced | 31 MB | 20,4 % | 14,8 % (0,70) | 3,2 % | 7,9 % | 3,6 % | 27,4 % | 14,1 % | 62,5 % | 3,6 % | 0,081 | 179 MB |
| pyannote-3.0 | nemo-speakernet | 25 MB | 22,2 % | 17,6 % (0,60) | 3,0 % | 6,3 % | 8,4 % | 29,2 % | 14,3 % | 87,5 % | 8,6 % | 0,051 | 128 MB |
| pyannote-3.0 | 3dspeaker-campplus-zh-cn-common | 30 MB | 23,0 % | 16,7 % (0,60) | 3,0 % | 6,1 % | 7,6 % | 28,8 % | 17,1 % | 50,0 % | 5,5 % | 0,075 | 180 MB |
| pyannote-3.0 | wespeaker-resnet34-LM-voxceleb | 28 MB | 23,3 % | 23,3 % (0,60) | 3,0 % | 5,7 % | 14,6 % | 33,5 % | 17,4 % | 50,0 % | 18,3 % | 0,091 | 186 MB |
| pyannote-3.0 | wespeaker-campplus-LM-voxceleb | 31 MB | 34,5 % | 31,4 % (0,90) | 3,0 % | 6,2 % | 22,2 % | 40,5 % | 26,9 % | 62,5 % | 22,4 % | 0,074 | 183 MB |

## App-Modus: Stücke à 180 s, Sprecher über Stücke zusammengeführt

Regel der App (`RecordingSpeakers`, Schwelle nach `RecognitionPolicy`, auf CAM++ abgestimmt). Gleiche Cluster-Schwelle wie „beste“.

| Embedding | DER ganze Aufnahme | DER in Stücken | Verw. ganze | Verw. Stücke | Sprecherzahl richtig (Stücke) |
|---|---|---|---|---|---|
| pyannote-3.0 / nemo-titanet-small | 12,9 % | 14,9 % | 3,9 % | 5,6 % | 100,0 % |
| pyannote-3.0 / 3dspeaker-eres2net-en-voxceleb | 13,1 % | 14,3 % | 4,0 % | 5,2 % | 100,0 % |
| reverb-v1 / nemo-titanet-small | 12,9 % | 13,9 % | 1,6 % | 2,4 % | 100,0 % |
| pyannote-3.0 / 3dspeaker-eres2net-base-200k | 13,3 % | 15,9 % | 4,4 % | 6,7 % | 87,5 % |
| pyannote-3.0 / 3dspeaker-campplus-zh_en-advanced | 14,0 % | 16,4 % | 4,8 % | 7,2 % | 100,0 % |
| pyannote-3.0 / nemo-titanet-large | 13,9 % | 15,7 % | 4,9 % | 6,5 % | 87,5 % |
| pyannote-3.0 / 3dspeaker-eres2netv2-common | 14,6 % | 14,6 % | 5,5 % | 5,6 % | 87,5 % |
| pyannote-3.0 / 3dspeaker-campplus-en-voxceleb | 14,9 % | 15,7 % | 5,9 % | 6,4 % | 87,5 % |
| reverb-v1 / 3dspeaker-campplus-zh_en-advanced | 14,8 % | 14,8 % | 3,6 % | 3,6 % | 62,5 % |
| pyannote-3.0 / nemo-speakernet | 17,6 % | 18,9 % | 8,4 % | 9,7 % | 75,0 % |
| pyannote-3.0 / 3dspeaker-campplus-zh-cn-common | 16,7 % | 16,3 % | 7,6 % | 7,3 % | 62,5 % |
| pyannote-3.0 / wespeaker-resnet34-LM-voxceleb | 23,3 % | 23,9 % | 14,6 % | 14,9 % | 50,0 % |
| pyannote-3.0 / wespeaker-campplus-LM-voxceleb | 31,4 % | 32,8 % | 22,2 % | 23,4 % | 50,0 % |

## Je Aufnahme (DER bei bester Schwelle)

| Embedding | callhome_de_4024 | callhome_de_4111 | callhome_de_4123 | callhome_de_4287 | callhome_de_4405 | callhome_de_4755 | callhome_de_4777 | callhome_de_4857 |
|---|---|---|---|---|---|---|---|---|
| pyannote-3.0 / nemo-titanet-small | 7,3 % | 5,8 % | 22,5 % | 20,2 % | 18,5 % | 12,9 % | 8,8 % | 13,1 % |
| pyannote-3.0 / 3dspeaker-eres2net-en-voxceleb | 7,3 % | 5,7 % | 25,1 % | 20,2 % | 19,2 % | 12,9 % | 8,8 % | 11,4 % |
| reverb-v1 / nemo-titanet-small | 9,2 % | 4,2 % | 28,5 % | 23,0 % | 16,8 % | 14,9 % | 8,0 % | 5,6 % |
| pyannote-3.0 / 3dspeaker-eres2net-base-200k | 7,3 % | 5,7 % | 22,5 % | 24,3 % | 20,7 % | 12,9 % | 8,1 % | 11,2 % |
| pyannote-3.0 / 3dspeaker-campplus-zh_en-advanced | 7,3 % | 6,4 % | 27,2 % | 20,2 % | 20,7 % | 12,9 % | 8,1 % | 15,3 % |
| pyannote-3.0 / nemo-titanet-large | 7,3 % | 5,7 % | 23,5 % | 20,2 % | 19,5 % | 16,7 % | 8,1 % | 16,2 % |
| pyannote-3.0 / 3dspeaker-eres2netv2-common | 7,3 % | 9,7 % | 28,0 % | 20,1 % | 20,7 % | 15,0 % | 7,9 % | 14,1 % |
| pyannote-3.0 / 3dspeaker-campplus-en-voxceleb | 7,4 % | 5,7 % | 24,1 % | 20,2 % | 33,9 % | 15,0 % | 8,8 % | 10,6 % |
| reverb-v1 / 3dspeaker-campplus-zh_en-advanced | 9,2 % | 5,2 % | 27,5 % | 23,7 % | 26,6 % | 19,4 % | 8,2 % | 5,6 % |
| pyannote-3.0 / nemo-speakernet | 7,4 % | 29,1 % | 27,4 % | 20,2 % | 24,7 % | 13,0 % | 11,4 % | 10,6 % |
| pyannote-3.0 / 3dspeaker-campplus-zh-cn-common | 7,8 % | 16,5 % | 21,2 % | 20,2 % | 20,5 % | 15,0 % | 21,9 % | 11,3 % |
| pyannote-3.0 / wespeaker-resnet34-LM-voxceleb | 8,3 % | 5,9 % | 60,6 % | 24,3 % | 28,8 % | 20,7 % | 12,9 % | 37,7 % |
| pyannote-3.0 / wespeaker-campplus-LM-voxceleb | 15,5 % | 23,6 % | 60,6 % | 24,3 % | 51,5 % | 19,7 % | 27,8 % | 36,1 % |

Umgebung: Intel(R) Xeon(R) Processor @ 2.30GHz, Linux-6.18.44-fc-v1362-x86_64-with-glibc2.39, Python 3.13.18, sherpa-onnx 2.0.3, 4 Threads.
