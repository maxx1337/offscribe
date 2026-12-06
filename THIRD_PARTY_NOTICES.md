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
