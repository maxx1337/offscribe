# Sprechermodelle auf `callhome_de`

8 Aufnahmen, 48,0 min, 16 Sprecher. CallHome Deutsch (BrunoHays/callhome-telephony@1d5dbbc6, CC-BY-NC-SA-4.0), Ausschnitt 3–9 min, Referenz: Silero VAD je Kanal

DER mit Collar ±0,25 s, Überlappung zählt mit. **DER (CV)**: Cluster-Schwelle auf der einen Hälfte der Aufnahmen gewählt, auf der anderen gemessen (2-fach). **Beste**: beste Schwelle über alle (optimistisch). **Verw.**: Sprecherverwechslung bei bester Schwelle. **Sprecherzahl**: Anteil Aufnahmen mit richtiger Zahl. **RTF** und **Speicher**: die ersten 10 min (höchstens) der längsten Aufnahme in eigenem Prozess, Speicher = Spitzen-RSS über dem Python-Grundbedarf.

| Segmentierung | Embedding | Größe | DER (CV) | DER beste (Schwelle) | Miss | FA | Verw. | ohne Collar | Sprecherzahl vorgegeben | Sprecherzahl richtig | EER | RTF | Speicher |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| pyannote-3.0 | 3dspeaker-eres2net-en-voxceleb | 28 MB | 13,1 % | 13,1 % (0,8) | 3,0 % | 6,1 % | 4,0 % | 24,9 % | 13,1 % | 100,0 % | 2,5 % | 0,130 | 325 MB |
| pyannote-3.0 | 3dspeaker-campplus-zh_en-advanced | 30 MB | 14,0 % | 14,0 % (0,7) | 3,0 % | 6,2 % | 4,8 % | 25,5 % | 13,9 % | 87,5 % | 3,6 % | 0,097 | 180 MB |
| pyannote-3.0 | 3dspeaker-campplus-en-voxceleb | 31 MB | 18,8 % | 14,9 % (0,8) | 3,0 % | 6,0 % | 5,9 % | 26,5 % | 12,7 % | 75,0 % | 2,2 % | 0,090 | 183 MB |
| pyannote-3.0 | 3dspeaker-campplus-zh-cn-common | 30 MB | 23,0 % | 16,7 % (0,6) | 3,0 % | 6,1 % | 7,6 % | 28,8 % | 17,1 % | 50,0 % | 5,5 % | 0,092 | 181 MB |

## App-Modus: Stücke à 180 s, Sprecher über Stücke zusammengeführt

Regel der App (`RecordingSpeakers`, Schwelle nach `RecognitionPolicy`, auf CAM++ abgestimmt). Gleiche Cluster-Schwelle wie „beste“.

| Embedding | DER ganze Aufnahme | DER in Stücken | Verw. ganze | Verw. Stücke | Sprecherzahl richtig (Stücke) |
|---|---|---|---|---|---|
| pyannote-3.0 / 3dspeaker-eres2net-en-voxceleb | 13,1 % | 14,3 % | 4,0 % | 5,2 % | 100,0 % |
| pyannote-3.0 / 3dspeaker-campplus-zh_en-advanced | 14,0 % | 16,4 % | 4,8 % | 7,2 % | 100,0 % |
| pyannote-3.0 / 3dspeaker-campplus-en-voxceleb | 14,9 % | 15,7 % | 5,9 % | 6,4 % | 87,5 % |
| pyannote-3.0 / 3dspeaker-campplus-zh-cn-common | 16,7 % | 16,3 % | 7,6 % | 7,3 % | 62,5 % |

## Je Aufnahme (DER bei bester Schwelle)

| Embedding | callhome_de_4024 | callhome_de_4111 | callhome_de_4123 | callhome_de_4287 | callhome_de_4405 | callhome_de_4755 | callhome_de_4777 | callhome_de_4857 |
|---|---|---|---|---|---|---|---|---|
| pyannote-3.0 / 3dspeaker-eres2net-en-voxceleb | 7,3 % | 5,7 % | 25,1 % | 20,2 % | 19,2 % | 12,9 % | 8,8 % | 11,4 % |
| pyannote-3.0 / 3dspeaker-campplus-zh_en-advanced | 7,3 % | 6,4 % | 27,2 % | 20,2 % | 20,7 % | 12,9 % | 8,1 % | 15,3 % |
| pyannote-3.0 / 3dspeaker-campplus-en-voxceleb | 7,4 % | 5,7 % | 24,1 % | 20,2 % | 33,9 % | 15,0 % | 8,8 % | 10,6 % |
| pyannote-3.0 / 3dspeaker-campplus-zh-cn-common | 7,8 % | 16,5 % | 21,2 % | 20,2 % | 20,5 % | 15,0 % | 21,9 % | 11,3 % |

Umgebung: Intel(R) Xeon(R) Processor @ 2.30GHz, Linux-6.18.44-fc-v1300-x86_64-with-glibc2.39, Python 3.13.18, sherpa-onnx 2.0.3, 4 Threads.
