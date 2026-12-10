# Fremdcode und Lizenzen

Der Plaud-Protokoll-Kern (`shared/src/commonMain/kotlin/de/offscribe/core/plaud`, `.../audio`) ist eine
eigene Kotlin-Implementierung. Sie folgt den veröffentlichten Protokollbeschreibungen und
Referenzimplementierungen der folgenden Projekte. Beide stehen unter der MIT-Lizenz.

## OpenPlod

https://github.com/RemiPelloux/OpenPlod (Commit `d7826e8`)

```
MIT License

Copyright (c) 2026 Remi Pelloux and OpenPlod contributors

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

OpenPlod weist darauf hin, dass Teile von `jddavenportOpen/openplaud` abstammen, dessen Lizenzgrant
nicht eindeutig dokumentiert ist (siehe dort `THIRD_PARTY_NOTICES.md`). Übernommen haben wir nur
Protokollwissen, keinen Code daraus.

## plaude-archiver

https://github.com/roopen219/plaude-archiver (Commit `e87f345`)

```
MIT License

Copyright (c) 2026 roopen219

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Testvektoren

RFC 8439 (ChaCha20 and Poly1305 for IETF Protocols), Abschnitte 2.3.2, 2.5.2 und 2.8.2.

## Kotlin Agent Skills (JetBrains)

`.claude/skills/kotlin-tooling-agp9-migration` und `.claude/skills/kotlin-tooling-native-build-performance`
stammen unverändert aus https://github.com/Kotlin/kotlin-agent-skills (Commit `087f568`),
Apache License 2.0, Copyright JetBrains s.r.o. Nur Anleitungen für KI-Agenten, kein App-Code.

## sherpa-onnx (Android- und iOS-App, als Binärbibliothek)

https://github.com/k2-fsa/sherpa-onnx, Version 1.13.4. Lizenz: Apache License 2.0
(geprüft an `LICENSE` im Repository). Rechteinhaber: die sherpa-onnx-Autoren (die `LICENSE` nennt keinen einzelnen).
Android-AAR und iOS-Archiv stammen vom Hugging-Face-Spiegel des Maintainers (`csukuangfj2/sherpa-onnx-libs`), siehe E-022.
Volltext: https://www.apache.org/licenses/LICENSE-2.0

## ONNX Runtime (in der sherpa-onnx-AAR enthalten)

https://github.com/microsoft/onnxruntime. Lizenz: MIT (laut Paket-Metadaten auf PyPI).
Copyright Microsoft Corporation.

## Sprachmodell NVIDIA stt_de_fastconformer_hybrid_large_pc

https://huggingface.co/nvidia/stt_de_fastconformer_hybrid_large_pc, int8-Export von
`csukuangfj/sherpa-onnx-nemo-transducer-stt_de_fastconformer_hybrid_large_pc-int8` (Revision `df32693`).
Lizenz: CC-BY-4.0 (geprüft an den Hugging-Face-Metadaten). Das Modell liegt nicht im Repository.
Es wird per Skript geladen und für Tests ins Test-APK gepackt. Wird es mit der App verteilt, muss die
App diese Namensnennung anzeigen: "Model: NVIDIA stt_de_fastconformer_hybrid_large_pc, CC BY 4.0, converted to ONNX (int8)."

## Sprachmodell Cohere Transcribe 2 Nano

https://huggingface.co/CohereLabs/cohere-transcribe-2.0-nano (Cohere und Cohere Labs), Lizenz: Apache License 2.0
(geprüft an den Hugging-Face-Metadaten). 4-Bit-ONNX von whisperian, neu veröffentlicht von melser, für sherpa-onnx
angeordnet von Sporer (`Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4`, Revision `3091c248`, mit `LICENSE` und
`NOTICE.md`). Das Modell liegt nicht im Repository; die App zeigt die Namensnennung beim Modell an (E-022).

## Segmentierung aus pyannote speaker-diarization-community-1 (in der App)

https://huggingface.co/pyannote/speaker-diarization-community-1 (pyannoteAI), Lizenz: CC BY 4.0 (geprüft an den
Hugging-Face-Metadaten). Bezogen über den ungesperrten Spiegel `pyannote-community/speaker-diarization-community-1`,
Revision `8a527374977391da736e0daaef26855d949d9685` (Dateien gleich dem Original). **Geändert:** nur das
Segmentierungsmodell, von PyTorch nach ONNX (fp32) exportiert, mit Metadaten für sherpa-onnx; liegt mit Skript und
Hinweis im Repository `maxx1337/offscribe-models` (`speakers/pyannote-community-1-segmentation/`). Die App zeigt die
Namensnennung im Testbildschirm bei „Sprecher erkennen“ an (`BundledModels.SPEAKER_ATTRIBUTION`, E-026).
Volltext: https://creativecommons.org/licenses/by/4.0/

## Sprechermodell 3D-Speaker CAM++ zh_en advanced (in Release-Builds)

https://github.com/modelscope/3D-Speaker, ONNX von sherpa-onnx (`3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx`).
Lizenz: Apache License 2.0 (laut `docs/sprechererkennung.md`, E-013). Volltext: https://www.apache.org/licenses/LICENSE-2.0

## Silero VAD (in der App)

https://github.com/snakers4/silero-vad, Lizenz: MIT. Copyright Silero Team. In der App für lange Aufnahmen (E-009).

