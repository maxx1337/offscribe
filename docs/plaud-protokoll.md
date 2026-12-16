# Plaud-Protokoll (Note Pro, Protokollversion 20)

Dieses Dokument sammelt, was über das Bluetooth-Protokoll bekannt ist, **mit Quelle**.
Nichts davon ist bisher an unserem eigenen Gerät geprüft.

**Quellen** (Stand 2026-12-06):

| Kürzel | Repo | Commit | Lizenz |
|---|---|---|---|
| [PA] | [roopen219/plaude-archiver](https://github.com/roopen219/plaude-archiver), `PLAUD_NOTE_PRO_PROTOCOL.md` | `e87f345` | MIT |
| [OP] | [RemiPelloux/OpenPlod](https://github.com/RemiPelloux/OpenPlod), `src/sync/plaud-*.ts`, Android `DirectPlaud*.kt` | `d7826e8` | MIT |
| [SDK] | [Plaud-AI/plaud-sdk-public](https://github.com/Plaud-AI/plaud-sdk-public), README | `HEAD` 2026-12-06 | Apache-2.0, SDK-Binaries proprietär |
| [PD] | [Shawn-TKD/plaud-direct-pc-research](https://github.com/Shawn-TKD/plaud-direct-pc-research), README | `c093c85` | Apache-2.0 |
| [HLA] | [hardware-liberation-army/plaude-hla](https://github.com/hardware-liberation-army/plaude-hla), `docs/` | `6861371` | Hardware Liberation License 1.0 |
| [OD] | [naeemarsalan/opendict](https://github.com/naeemarsalan/opendict), `PLAUD_BLE_Protocol_Specification.md`, `OpenDicta/src/ble/` | `1dfeb0f` | siehe Repo |

[PA] und [OP] berichten jeweils einen erfolgreichen End-to-End-Test an **einer** Note Pro
(Firmware 1.0.0 bei [PA], Protokoll 20).

## Erkennung (Advertisement)

- Herstellerdaten mit Company-ID `0x005D`. Mit den 2 ID-Bytes vorne (wie iOS sie liefert):
  `[2]=2`, `[3..4]` Projekt (881/883 = Note Pro), `[5]=4`, `[10]=8`, `[11..18]` Seriennummer (8 Byte),
  `[20..21]` Protokollversion. [OP] `plaud-protocol.ts`, [PA]
- Modell aus den ersten 3 Ziffern der Seriennummer: 881 Note Pro, 888 Note, 880 NotePin,
  882 NotePin S, 860 Plaud One. [PA]; 883 als Note Pro: [OP]
- **Protokoll 22 (Nutzer, 2026-12-16):** Nach einem Firmware-Update meldet der eigene Note Pro Protokoll 22 statt 20
  (Firmware-Version noch nicht notiert). Offscribe hatte nur genau 20 zugelassen und brach vor dem Verbinden ab.
  Das Plaud-SDK schaltet die verschlüsselte Sitzung für `portVersion >= 20` ein ([HLA] `docs/protocol/ble-protocol-spec.md`,
  `docs/reverse-engineering.md`; [OP] `plaud-protocol.ts`: `encrypted = version >= 20`; [PD] `DeviceManager.kt`:
  „portVersion >= 20 pre-handshake path“), ECDH erst bei 30 [PA]. Alle anderen versionsabhängigen Stellen prüfen nur
  `>= 3`, `>= 7`, `>= 9`. Deshalb behandelt Offscribe 20–29 wie 20 (`PlaudAdvertisement.isRsaSession`). **Unbestätigt**,
  ob 22 sonst etwas ändert; schickt der Rekorder statt der RSA-Antwort das ECDH-Startpaket `0xFE30` [PA], meldet
  Offscribe das ausdrücklich (`PlaudEcdhSessionRequired`). Öffentlich ist zu Protokoll 22 nichts dokumentiert (Suche 2026-12-16).
  **Ergebnis am Gerät (Nutzer, 2026-12-16, iPhone):** Der Rekorder trennt die Verbindung direkt nach der Signatur (0xFE10,
  256 Byte, 3 Pakete, MTU 244), ohne 0xFE11 oder 0xFE12 zu schicken; auch nach neuer Einrichtung (neues `sn-sign`).
  Das Plaud-SDK (Android-AAR 1.0.18 vom 2026-12-16, mit CFR dekompiliert) unterscheidet 22 nicht von 20: einzige
  Schwelle `portVersion >= 20`, Signatur in 100-Byte-Stücken an 0xFE10 wie bei uns, 0xFE20 nur in `recoveryConnectBleDevice`
  (`PRE_HANDSHAKE_AND_CLEAR`: löscht den gespeicherten Client-Schlüssel, [PD] `firmware-research/REVERSE-ENGINEERING.md`;
  schreibender Befehl, nicht freigegeben). Laut [PD] speichert der Rekorder genau einen Client-RSA-Schlüssel und prüft die
  Signatur mit einem eingebauten Plaud-Schlüssel; ein Firmware-Update könnte diesen Schlüssel oder die Regeln ändern
  (unbestätigt). Mitschnitt der Plaud-App beim Verbinden steht aus.
  **Gerätediagnose nach dem Update (Nutzer, 2026-12-16, iOS):** Herstellerdaten `02 7303 04 56 060101 08 <Seriennummer> 44 1600 04 0101`.
  Gelesen wie der SDK-Parser ([PD] `pc-bridge/src/plaud_pc/advertisement.py`): Versionstyp `V` (0x56), Versionscode
  0x010106 = **Firmware V1.1.6**, Protokoll 22. GATT: Dienst 0x1910 mit `b001` (read), `2bb1` (write, writeWithoutResponse),
  `2bb0` (notify), `b004` (indicate); dazu `000002fd-…` (`fd03`–`fd05`), 180F, 180A, 1804 und `15190001-…`. MTU 247.
  `b004` und `000002fd-…` kennt auch [OD] (opendict `PlaudConnection.ts`, Protokoll 20); keine Kopplungspflicht sichtbar.
  **Mitschnitt der Plaud-App mit V1.1.6 / Protokoll 22 (Nutzer, 2026-12-16, iOS-Sysdiagnose `bluetoothd-hci-latest.pklg`,
  nicht im Repo):** Die Plaud-App nutzt **nicht** mehr die RSA-Sitzung, sondern die **ECC-Sitzung**, die [PA] für Protokoll 30
  beschreibt. Beobachtete Folge auf `2bb1`/`2bb0`:
  1. App → `0xFE36` `00` (1 Byte; neu, bei [PA] nicht beschrieben: fordert offenbar die ECC-Sitzung an).
  2. Rekorder → `0xFE30`, 147 Byte: `02` (auth_mode 2 = Wiederverbinden), `00` (unbekannt), nonce_dev (16), sig (64),
     eph_dev_pub (65, beginnt mit `04`, unkomprimierter P-256-Punkt).
  3. App → `0xFE31`, 145 Byte: nonce_app (16), sig2 (64), eph_app_pub (65).
  4. Rekorder → `0xFE34` `00 0c`.
  5. Danach nur noch verschlüsselte Pakete `seq u32 LE || Chiffrat+Tag`; App-Zähler ab 1, Rekorder-Zähler mit gesetztem
     Bit 31 (`…0080`). Inhalt ohne Schlüssel nicht lesbar.
  Kein `0xFE10`, kein RSA. Offscribes Signatur an `0xFE10` beantwortet der Rekorder deshalb mit Trennen. Für die Sitzung
  braucht die App laut [PA] den gespeicherten Geräteschlüssel (zum Prüfen von sig) und den ECC-Schlüssel des Kontos
  (zum Signieren von sig2), die die Plaud-App aus der Cloud holt (`GET /device-app/device/security/user-safe-key`,
  bei der Erstkopplung `POST /device-app/auth/verify-device`, `sign-auth`). Sitzungsschlüssel laut [PA]: ECDH →
  HMAC-SHA256 mit `nonce_dev || nonce_app` → HKDF-Expand `plaud-v2:ble-session`, 56 Byte (Schlüssel, Nonce, AAD).
  Was genau signiert wird, ist unbestätigt; prüfbar mit den Schlüsseln aus dem Konto gegen diesen Mitschnitt.
  **Bestätigt (2026-12-16, offline am Mitschnitt mit dem öffentlichen ECC-Kontoschlüssel aus `user-safe-key`):**
  `sig2` ist ECDSA P-256 mit SHA-256, roh `r || s` (je 32 Byte, big-endian), über
  `nonce_dev || nonce_app || Seriennummer (16 ASCII-Zeichen) || eph_dev_pub (65) || eph_app_pub (65)`.
  `sig` des Rekorders passt nicht zum Kontoschlüssel (stammt vom Geräteschlüssel, den Offscribe nicht hat).
  `user-safe-key` liefert `key_type` (Text), `key_version` (1), `user_ecc_priv_base64` (Base64 von PEM `EC PRIVATE KEY`),
  `user_ecc_pub_base64` (Base64 von PEM `PUBLIC KEY`, P-256).
  Verschlüsselte Pakete danach: `seq u32 LE` **im Klartext** (App 1, 2, …; Rekorder `0x80000001`, …), dann Chiffrat und
  16 Byte Tag. Das erste App-Paket hat 38 Byte Klartext, so lang wie der Handshake (1) mit 32-Zeichen-Token.
  Unbestätigt: Ableitung der Sitzungsschlüssel ([PA]), AEAD (ChaCha20-Poly1305 wie bei 20 oder AES-GCM), Nonce und AAD je Paket.
  **Bestätigt am Mitschnitt (2026-12-16):** der Klartext enthält die Folgenummer nicht (kürzeste App-Pakete haben 3 Byte
  Klartext, nur der Befehl), und die Nonce ist **nicht** fest: App-Pakete mit gleichem Befehlskopf ergeben per XOR
  keine Nullbytes, der Schlüsselstrom wechselt also je Paket (anders als bei Protokoll 20, [HLA] `docs/protocol/decryption.md`).
  Wie die Folgenummer in die Nonce eingeht, ist unbestätigt; Offscribe probiert die Kandidaten
  (`PlaudEccSessionCipher.Variant`), merkt sich je Rekorder die funktionierende und nach einem Abbruch die nächste.
  **Aufnahmen nach V1.1.6 (2026-12-16, am Gerät):** `PLAUD.AI` mit **Version 2** im Kopf. Laut [PA] liegt im
  Schlüsselblock ab 256 ein flüchtiger P-256-Schlüssel `[0:65]` und der verpackte Inhaltsschlüssel `[65:97]`, HKDF-Info
  `plaud-v2:audio-encrypt`. Unbestätigt: ECDH mit dem ECC-Kontoschlüssel, Salt, Entpacken, und dass der Körper wie bei
  Version 1 ChaCha20 mit Zähler und Nonce aus dem Kopf ist. Offscribe probiert die Kandidaten (`PlaudAudioKeyV2`) und
  nimmt den, dessen Klartext mit `OggS` beginnt.
  Die Signatur `sig` des Rekorders prüft Offscribe nicht (Geräteschlüssel fehlt); der flüchtige Schlüssel des
  Rekorders ist damit nicht authentifiziert.
- **Protokoll 30** (ECDH P-256 statt RSA) existiert bei neueren Geräten (Plaud One belegt). [PA]
  Ob die *Note Pro Flow Edition* 20 oder 30 spricht, ist **unbekannt**. Code: `PlaudAdvertisement`.
- **Am eigenen Gerät beobachtet (2026-12-10, Note Pro, Firmware vor V1.1.6, Windows-Scan mit `bleak`, nur zuhören):**
  Herstellerdaten (ohne die ID-Bytes) `02 7303 04 xxxxxxxx 08 <Seriennummer 8 Byte> 44 1400 04 0101`: Projekt 883,
  Seriennummer-Präfix 883, **Protokollversion 20**. Byte `[17]` (0x44) und die 4 Byte nach `[3]=4` sowie das Ende
  `04 0101` sind unbekannt. Zusätzlich Dienst-UUID `0x504C` im Advertisement (nicht 0x1910). **Kein iBeacon** (Apple
  0x004C) in 60 s. Die Plaud-App nutzt für „Auto-transfer“ laut Plaud-SDK-Doku einen iBeacon ab Firmware 1.7.0 und
  Standort „Immer“ (docs.plaud.ai `plaud-embedded/ios-sdk`, unbestätigt, Seite aus der Sandbox nicht erreichbar).
  Zweiter Scan (2026-12-10, „Auto-Übertragung“ in der Plaud-App eingeschaltet, iPhone zeigt den Rekorder in den
  Bluetooth-Einstellungen dauerhaft als verbunden): gleiche Herstellerdaten, aber **andere Bluetooth-Adresse** (zufällige,
  wechselnde Adresse, vermutlich RPA). **Solange er mit dem iPhone verbunden ist, sendet er keine Werbung**; der Scan sah
  ihn erst mit ausgeschaltetem iPhone-Bluetooth. Auch dann kein iBeacon in 60 s. Die Plaud-App begründet „Standort
  immer“ so: „um gekoppelte Geräte in der Nähe zu erkennen und automatisch über Bluetooth erneut zu verbinden“
  (Systemdialog der Plaud-App, Screenshot des Nutzers); wie genau, ist unbestätigt. Folge: Wiederfinden über die
  Adresse ist ohne Kopplung unsicher (Android-Teil von E-025); iOS löst die Adresse nur für ein gekoppeltes Gerät
  stabil auf (unbestätigt).
- **iBeacon beim Aufnahmestart (2026-12-10, gleicher Rekorder (Firmware vor V1.1.6, Protokoll 20), Auto-Übertragung der Plaud-App an, iPhone-Bluetooth aus,
  Scan 300 s):** ~20 s nach dem Start einer Aufnahme am Rekorder ein iBeacon von einer eigenen, wieder anderen
  zufälligen Adresse: UUID = die ersten 15 Zeichen der Seriennummer als ASCII, dann Byte `0x01`
  (`<15 ASCII-Zeichen der Seriennummer> 01`), Major 1, Minor 0, TX −59 dBm. Vermutlich weckt sich die Plaud-App darüber
  per Core-Location-Regionsüberwachung („Standort immer“). Unbestätigt: ob der Beacon auch beim Stopp, ohne
  Auto-Übertragung in der Plaud-App oder zu anderen Zeiten kommt, und was Major/Minor bedeuten. Damit ist die
  Angabe „kein iBeacon“ oben überholt: in den 60-s-Scans lief keine Aufnahme.
- **iBeacon, zweiter Scan (2026-12-10, gleicher Rekorder: Note Pro, Firmware vor V1.1.6, Protokoll 20; 60 s):** etwa **alle 10 s** ein Beacon, das letzte UUID-Byte ist
  ein **Zähler 0–9**, der Major hat denselben Wert (…`07` Major 7, …`08` Major 8, …`09` Major 9, …`00` Major 0 …),
  Minor 0, TX −59 dBm, Adresse fest während des Scans. Laut Nutzer sendet der Rekorder den Beacon **nur, wenn in der
  Plaud-App „Autom. App-Übertragung“ eingeschaltet ist**. Unbestätigt: ob er ihn auch ohne laufende Aufnahme sendet,
  ob die Einstellung im Rekorder gespeichert ist (Beacon auch, wenn die Plaud-App kein Bluetooth mehr darf) und ob er
  während einer Verbindung zum iPhone weiter sendet. Offscribe überwacht deshalb alle zehn UUIDs (E-027).

## GATT

Service `0x1910`, Notify `0x2BB0` (Gerät → App), Write `0x2BB1` (App → Gerät). [PA], [OP]
MTU 247 anfordern; das Protokoll braucht mindestens 104 Byte pro Schreibvorgang. [OP]

## Ablauf

1. **Signatur senden** (unverschlüsselt): Plauds RSA-2048-Signatur über die Seriennummer (256 Byte)
   in Stücken `[0xFE10 u16][gesamt u8][index u8][≤100 Byte]`. [PA], [OP]
2. Antwort `0xFE11`: Das Gerät kennt den Nutzerschlüssel noch nicht. Dann den öffentlichen Schlüssel
   (PEM-Text) als `0xFE12`-Stücke senden. Bei einem bereits gebundenen Gerät wurde das übersprungen. [PA]
3. **Sitzungsgeheimnis:** Das Gerät schickt `0xFE12`-Stücke (bis 3), zusammen 256 Byte, RSA PKCS#1 v1.5
   verschlüsselt mit dem Nutzerschlüssel. Entschlüsselt 80 Byte: Schlüssel[32] | Nonce[12] | AAD[12] |
   ChaCha20-Poly1305-Chiffrat von `PLAUD.AI` (24 Byte). [PA], [OP]
4. Ab jetzt ist jedes Paket in beide Richtungen `ChaCha20-Poly1305(seq u32 ‖ Paket)` mit fester Nonce.
   Unser erster `seq` ist 2; eingehende `seq` müssen strikt steigen. [PA], [OP]
5. **Handshake** (Befehl 1): `01 01 00 | 02 00 P | Token[32]`. Token = Plaud-User-ID, rechts mit `0`
   auf 32 Zeichen aufgefüllt. Antwortet das Gerät mit Befehl 2 (Serienprüfung), erneut mit `P=1` senden. [PA]
   Antwort: `[3]` Status (0 ok, 1 Token passt nicht, 2 Aufnahme läuft, 3 am Gerät abgelehnt,
   4 Serienprüfung fehlgeschlagen, 255 nicht im Pairing-Modus), `[4..5]` Protokoll, `[6..7]` Zeitzone,
   `[8]` Kanäle, `[9]` WLAN, `[10]` „no NS/AGC“ (gesetzt = ohne Rauschunterdrückung und Pegelregelung),
   `[11]` Ogg, letzte 4 Byte „version type and version code“. [PA]
   Beobachtet: `010100001400051e0101000156000701` (also NS/AGC an). [PA]
   Die App zeigt `[10]` und die letzten 4 Byte (roh) auf dem Plaud-Bildschirm (`PlaudStatus`), am eigenen Gerät unbestätigt.
6. **Liste** (Befehl 26): Anfrage `id u32, start u32, flag u8`. Antwort `[3..6]` id-Echo, `[7..8]` Anzahl,
   `[9..10]` Index des ersten Eintrags, dann je 10 Byte: `session_id u32` (= Startzeit, Unix-Sekunden),
   `size u32`, 2 Attributbytes. Mehrere Antwortpakete möglich. [PA], [OP]
7. **Download** (Befehl 28): `session_id u32, von u32, bis u32`. Antwort: Kopf (Befehl 28, `[7]` Status 0),
   Datenpakete `[0x02][session_id u32][offset u32][len u8][Daten]`, Endmarke mit Offset `0xFFFFFFFF`
   und Code 1, dann Befehl 29 mit `session_id` und 16-Bit-Prüfwert. [PA], [OP]
   **Algorithmus des Prüfwerts unbestätigt** (beobachtet `0xFFFF`); wird nur protokolliert.
8. Ungefragte Pakete kommen zwischendurch (z. B. Befehl 9 Akku, Befehl 141). [PA] Befehl 9 = `[3]` lädt,
   `[4]` Prozent ([PD] `firmware-research/USB-WIFI-RE-20261020.md`, NotePin S). Die App sammelt sie unter
   „Meldungen des Rekorders“ (nur im Speicher, `DeviceReport`), um zu lernen, was beim Aufnahmestart kommt.

   **Am eigenen Gerät beobachtet (2026-12-10, Note Pro, Firmware vor V1.1.6, Protokollversion nicht notiert):** direkt nach
   dem Verbinden Befehl 9 „Akku 100 %“, Befehl 141 `00000000`, zwei Sekunden später Befehl 138 `ff010000`
   (138 steht in der Befehlstabelle von [PD], Bedeutung unbekannt).
   Danach kommt 138 `ff010000` etwa alle 10 s. Aufnahme am Rekorder gestartet und nach ~9 s gestoppt:
   - Befehl 20 `19021a6b 00 04 00 00 00 01`: die ersten 4 Byte sind die `session_id` (u32, Startzeit 01:36:25 UTC,
     eine Sekunde vor der Meldung) → **Aufnahme gestartet**. Rest unbekannt.
   - Befehl 23 `19021a6b 01 01 009a0000`: dieselbe `session_id` → **Aufnahme beendet**. Zweiter Versuch (Start,
     nach ~10 s Markierung, ~10 s später Stopp): 20 `4a031a6b 000400000001`, dann erst beim Stopp 23
     `4a031a6b 0101 000e0200`. **Die Markierung sendet keine Meldung.** `[6..9]` als u32 = 39 424 bzw. 134 656,
     etwa 4,4 kB/s, vermutlich die Dateigröße (unbestätigt, mit der Liste vergleichen). `[4]`, `[5]` unbekannt.
   Pause/Fortsetzen sind 21/22 (Mitschnitt der Plaud-App, siehe unten). Offscribe zeigt „Rekorder nimmt gerade auf“ und lädt nach 23 die Liste neu (`DeviceReport.recordingStarted/Stopped`).

**Weitere Befehle der Firmware** (nicht gesendet; [PD] `firmware-research/USB-WIFI-RE-20261020.md`, Befehlstabelle
aus der NotePin-S-Firmware 1.2.7, Bedeutungen dort aus dem Code geschlossen, Nutzdaten unbekannt): 3 Status,
6 Speicher, 10/14/15/18/21 WLAN, 20–23 Aufnahmesteuerung, 24/25, 101–104 und 107–109 Einstellungen (103 und 109
schreiben einen Wert), 30 Löschen, 38 Markierung, 50/51 Firmware-Update, 128 „Wo ist?“. Aufnahmesteuerung ist nach
E-024 erlaubt, sobald ihr Format belegt ist; Einstellungen (z. B. Rauschunterdrückung) nicht. Die Plaud-App bietet
laut Plaud-Support nur den Aufnahmemodus Enhance/Endurance/Adaptive, keinen Schalter für die Rauschunterdrückung.

**Offene Fragen (unbestätigt):** Keine Quelle beschreibt einen Befehl, der eine Aufnahme am Rekorder abspielt oder Audio
live überträgt; „Laden und abspielen“ lädt deshalb die eine Aufnahme mit Befehl 28 und spielt sie auf dem Handy ab.
Wo die Markierungen stehen, die man während der Aufnahme per Knopfdruck setzt, ist unbekannt (Kandidaten: die zwei
Attributbytes der Liste, unbekannte Felder im Container-Kopf). Die App zeigte dafür die Attributbytes je Aufnahme
als „Zusatzbytes“ an (bis 2026-12-10).
Beobachtet (Nutzer, 2026-12-09, Firmware unbekannt, Protokoll 20 laut App): Die Attributbytes sind bei allen
Aufnahmen `01 00`, mit und ohne Markierung. Die Markierungen stehen also nicht in der Liste.
Beobachtet (Nutzer, 2026-12-09, Firmware unbekannt, Protokoll 20, zwei Aufnahmen à ~30 s, eine mit zwei Markierungen):
Kopf-Offset 0x0C–0x0D unterscheidet sich je Datei (Bedeutung unbestätigt), 0x10–0x2F enthält einen festen
Platzhalter-Text, sonst sind die unbekannten Felder 0. Opus-Kommentar `VENDOR=PALUD.AI` (sic). Der Zusatz-Stream
(eigene Seriennummer) hat ein Paket je Opus-Seite: zuerst 300 Byte mit `PLAUD.AI` am Anfang, dann je 23 Byte; die
ersten sechs waren bei beiden Aufnahmen nur 0.

**Tonformat (beobachtet, Nutzer, 2026-12-10, Firmware unbekannt, Protokoll 20):** OpusHead mit 1 Kanal und Eingangsrate
16 000 Hz, Datei im Mittel 34 kbit/s einschließlich Ogg-Rahmen und Zusatz-Stream (passt zu 32 kbit/s Opus, [OP]). Die
Wiedergabe mit 16 kHz in der App verliert also nichts. Die Rauschunterdrückung am Gerät war an (Handshake `[10]`).

**Markierungen (beobachtet, Nutzer, 2026-12-09, Firmware unbekannt, Protokoll 20):** Eine Markierung per Knopfdruck ist
ein 23-Byte-Paket im Zusatz-Stream, das nicht 0 ist: `50 54 41 47` (`PTAG`) | `01 01` | Zeit in ms u32 LE |
`00 00 00 03` | Rest 0. Gesehen: `B4 2D 00 00` = 11 700 ms und `54 60 00 00` = 24 660 ms in einer Aufnahme mit zwei
Markierungen (gesetzt bei etwa 10 und 20 s), die Aufnahme ohne Markierung hat kein solches Paket. Die Granule der
Seite liegt etwa 0,5 s später (587 520 / 48 000 = 12,2 s). Unbestätigt: ob die Zeit u16 oder u32 ist, was `01 01`
und `03` bedeuten, und ob es andere Arten von Paketen gibt.
Nächster Kandidat: Kopf und Ogg-Streams der Datei. „Dateidetails“ je geladener Aufnahme zeigte die unbekannten
Kopffelder (ohne Schlüssel), die Opus-Kommentare und den Zusatz-Stream (`PlaudFileDetails`, bis 2026-12-10 in der App).

**Mitschnitt der Plaud-App (Nutzer, 2026-12-11, Note Pro, Firmware vor V1.1.6, Protokoll 20, Plaud-App für iOS,
iOS 27.2.1, Bluetooth-Profil von Apple, `bluetoothd-hci-latest.pklg`; Mitschnitt nicht im Repo):** Lesbar ohne den
privaten Schlüssel, weil die Nonce fest ist (siehe Ablauf, Schritt 4): jedes Paket wird mit demselben Schlüsselstrom
verschlüsselt. Der Strom ergibt sich aus bekannten Klartexten (Zählerstand, `01 <Befehl u16>`, Handshake-Antwort mit
Status 0, Protokoll 20, Zeitzone +1, Akku-Meldung). Zählerstände, Befehle und Antworten passen danach durchgehend.

- **Befehl 8 = Einstellung lesen/schreiben:** `01 08 00 | op u8 | id u16 LE | [Wert u32 LE]`, op 1 = lesen, op 2 =
  schreiben. Antwort `01 08 00 | id u16 LE | Wert u32 LE`. Gelesen hat die App beim Verbinden die IDs 0x0F, 0x20, 0x18,
  0x14, 0x13, 0x17, 0x1B, 0x1A (alle Wert 0; Bedeutung unbekannt).
- **„Autom. App-Übertragung“ = Einstellung 0x31:** Die vier Schaltvorgänge des Nutzers (00:32:00 aus, :15 an, :30 aus,
  :45 an) sind genau vier Pakete `01 08 00 02 31 00 0v 00 00 00` mit v = 0 (aus) bzw. 1 (an), jeweils beantwortet mit
  `01 08 00 31 00 0v 00 00 00`. Die Plaud-App schreibt den Wert außerdem bei jedem Verbinden (nach Liste und 138).
  Mit 1 sendet der Rekorder den iBeacon (siehe Erkennung), mit 0 nicht (Nutzer).
- Weitere Befehle beim Verbinden (Bedeutung aus dem Mitschnitt geschlossen, unbestätigt): 4 mit `u32` Unix-Zeit + `01 00`
  (Uhrzeit stellen, Echo als Antwort), 108 (Antwort beginnt mit dem Gerätenamen als Text), 3 (Status, 18 Byte),
  24 → Antwort 33, 6 (Speicher, 27 Byte), 9 (Akku), 141, 26 (Liste). Auf Meldung 138 `ff010000` antwortet die App mit
  138 `ff 08`. Befehl 109 mit einem Byte (0 oder 1) etwa jede Minute, Antwort `00`.

**Zweiter Mitschnitt der Plaud-App (Nutzer, 2026-12-11, gleicher Rekorder und dieselbe Sitzung wie oben, Schlüsselstrom
aus den Paketen mit Offset `ffffffff` und der Download-Anfrage verlängert; `<sid>` = `session_id` der neuen Aufnahme):**

- **Aufnahmemodus = Einstellung 0x20** (Befehl 8 schreiben): 2 = adaptiv, 1 = Energiesparmodus, 0 = Leistungsmodus
  (01:21:30, :45, 01:22:00, Antwort jeweils mit demselben Wert). Schreiben ist nicht freigegeben (E-024).
- **Start** (01:22:50): App → `01 14 00 | 01 00`, Antwort 20 `<sid> 00 04 00 00 00 01` (wie die Meldung beim Start am
  Gerät). Direkt danach schickt die App 38 `<sid> 00000000 ffffff7f` (Antwort 38 `<sid> 00000000`) und 22 `<sid>`
  (Antwort 22 `<sid> 00 04 00 00 04 01`), dann Download (28) ab 0 bis 0x200 und ab 0x400 bis 0: **die App lädt die
  laufende Aufnahme live mit** („bis 0“ = offen, vermutlich bis zum Ende der Aufnahme; unbestätigt).
- **Pause** (01:23:10): App → 21 `<sid>`, Antwort 21 `<sid> 00 60010000 01`. **Weiter** (01:23:20): App → 22 `<sid>`,
  Antwort 22 `<sid> 00 5a010000 01`, danach wieder Download ab der bisherigen Größe bis 0. Die Werte `60010000` und
  `5a010000` sind unbekannt.
  **Datei nach Pause aus Offscribe** (Nutzer, 2026-12-11, Firmware/Protokoll wie oben): ließ sich nicht entschlüsseln
  („nicht lesbar“), ohne Pause schon. Mit dem technischen Grund in der Meldung: `Discontinuous Ogg stream: sequence 14
  after 12 (page 29)`, also **fehlt eine Ogg-Seite** (CRCs der übrigen Seiten stimmen). Unbestätigt: in welchem Stream
  (Opus oder Zusatz-Stream), ob genau beim Pausieren und ob immer nur eine Seite. Die Plaud-App lädt live mit und
  stört sich offenbar nicht daran. Offscribe akzeptiert seitdem übersprungene Seitennummern (`OggValidator`) und füllt
  die Lücke im Opus-Stream mit leeren Frames, die der Decoder als verloren behandelt (`OggOpusDemuxer`), damit die
  Zeit danach stimmt. Erlaubt sind höchstens 2 fehlende Seiten am Stück und keine vor dem Opus-Kopf; angezeigt wird
  die Lücke noch nicht (`missingPages` im Kern). Danach meldete die App „Ogg page after end of stream (page 30)“: auf
  Seite 29 (Nummer 14) folgt eine weitere Seite desselben Streams, Seite 29 trägt also vermutlich schon das Stream-Ende.
  Seitdem gilt auch: Stream-Ende mitten in der Datei mit Seiten danach und Seiten bis 2 Nummern zu spät (z. B. die
  fehlende 13 nach der 14) sind erlaubt; Fehlermeldungen hängen die Köpfe der letzten 6 Seiten an. Damit ließ sich die
  Aufnahme mit Pause lesen (Nutzer, 2026-12-11); das genaue Seitenlayout bleibt unbestätigt. Die erste Vermutung (neuer Ogg-Stream nach „Weiter“) war falsch; verkettete Streams werden
  trotzdem gelesen.
- **Stopp** (01:24:10): App → 23 `01`, Antwort 23 `<sid> 02 01 00ba0400` (`[6..9]` = 0x4BA00 = 309 760, die Größe in der
  Liste danach).
- **Markierungen aus der App** (01:23:30, :40) und **Fotos** (01:24:00): **kein Paket an den Rekorder**, nur die übliche
  109 (`016d0001`/`016d0000`). Die Plaud-App speichert sie offenbar nur bei sich.
- **Nach dem Stopp:** Liste (26), Download des Rests, dann **Befehl 30 `<sid>`, Antwort 31 `<sid> 00`**. Laut [PD] ist 30
  „Datei löschen“: **bestätigt** (Nutzer, 2026-12-11): mit eingeschalteter Auto-Übertragung lädt die Plaud-App jede
  Aufnahme sofort und löscht sie dann auf dem Rekorder. Danach 142 `02`/`03`/`05`/`06`, 143, 144, 146 mit kurzen Werten (Bedeutung unbekannt).

**Nicht verwendete Befehle:** 30 (Datei löschen) und alles, was bindet, resettet oder Firmware ändert.
Offscribe sendet sie nicht (`PlaudPackets.command` lässt sie nicht zu).

## Audio-Container "PLAUD.AI" (Version 1)

Aufnahmen liegen auf dem Gerät verschlüsselt. Header 512 Byte, little-endian. [PA], [OP]

| Offset | Feld |
|---|---|
| 0 | `PLAUD.AI` |
| 8 | Version u16 (1 = RSA, 2 = ECDH/Protokoll 30) |
| 10 | Headergröße u16 (512) |
| 48 / 50 / 52 | Dateityp, Kanäle, Verschlüsselungstyp (u16) |
| 54 | Dauer in Sekunden u32 |
| 128 | ChaCha20-Startzähler u32 |
| 132 | Nonce (12 Byte) |
| 144 | Segmentgröße u32 (0 bei allen gesehenen Note-Pro-Dateien) |
| 256 | RSA-verschlüsselter Inhaltsschlüssel (256 Byte) |

Inhalt = ChaCha20 ohne Authentifizierung → Ogg Opus (16 kHz, 32 kbit/s). Weil kein MAC existiert,
prüfen wir jede Ogg-Seite (CRC, steigende Sequenz, Stream-Ende; übersprungene Seiten sind erlaubt, siehe Pause). Plaud-Dateien enthalten einen zusätzlichen
Nicht-Opus-Stream, den Androids Extractor ablehnt. [OP] Verkettete Streams (neue erste Seite, RFC 7845 Abschnitt 3)
werden als eine Aufnahme gelesen (seit 2026-12-11, für Aufnahmen mit Pause).

## Schlüssel-Einrichtung (einmalig, Cloud)

Mit dem Nutzer-Token von `web.plaud.ai` (Cookie `pld_ut`, JWT; `sub` = User-ID = Bind-Token): [PA]

- `POST /device-app/device/sn-sign` `{"sns": [serial]}` → Signatur (256 Byte, statisch: gleicher Wert
  bei erneutem Abruf).
- `POST /device-app/e2ee/gen_key` `{}` → RSA-2048-Schlüsselpaar (PEM, PKCS#8).
- Header `X-Encrypt-Response: 1`; Antworten sind Fernet-verschlüsselt. Regionale Hosts per `-302`-Umleitung.

Alternative über die Partner-API (braucht Partner-Account): `/developer/api/open/partner/sdk/sn-sign`
und `.../gen-key`. [OP], [SDK]

**Offen:** Ob `gen_key` bei jedem Aufruf ein neues Paar liefert. Falls ja, darf es nur einmal aufgerufen
werden, sonst passt der Schlüssel nicht mehr zu den bereits verschlüsselten Aufnahmen.

## WLAN-Schnelltransfer (noch nicht implementiert)

Das Gerät öffnet einen Hotspot und schickt SSID und Passwort per Bluetooth. Das Handy verbindet sich,
betreibt einen WebSocket-Server auf Port 8081, das Gerät verbindet sich als Client. Frames: 8-Byte-Header
+ JSON, je Frame ChaCha20 oder AES-GCM mit Schlüssel aus der Bluetooth-Sitzung. [PD], [SDK]
Laut [SDK] etwa 10-mal schneller als Bluetooth. Keine offene Implementierung bekannt.

## Firmware mitschneiden und Geräte-Zugriff (Machbarkeit, 2026-12-11)

Frage des Nutzers: Lässt sich mit demselben Weg wie beim Start/Stopp-Mitschnitt (iPhone-Sysdiagnose →
`bluetoothd-hci-latest.pklg`, dann über den festen Schlüsselstrom entschlüsseln) auch ein **Firmware-Update
mitschneiden und die Firmware abspeichern**, und gibt es Befehle für **vollen Zugriff („Root“)** auf das eigene Gerät?
Bewertung nur aus den vorhandenen Quellen und dem bisher am eigenen Gerät Beobachteten; am Gerät noch nicht geprüft.

### Warum der Mitschnitt bei Befehlen funktioniert — und wo die Grenze liegt

Der Trick beruht allein darauf, dass die **Nonce fest ist** (Ablauf, Schritt 4): jedes Paket wird mit demselben
ChaCha20-Schlüsselstrom ab Offset 0 verschlüsselt. Entschlüsseln heißt also: aus Paketen mit **bekanntem Klartext**
(Zählerstand, `01 <Befehl u16>`, Status-0-Antwort, Akku) den Schlüsselstrom byteweise zurückrechnen und auf andere
Pakete anwenden. Entscheidend: Man gewinnt **nur so viele Schlüsselstrom-Bytes, wie das längste bekannte Klartextpaket
lang ist.** Für ein Byte an Position *n* im Strom braucht man irgendein bekanntes Paket, das bis *n* reicht.

**Firmware-Nutzdaten sind unbekannter Klartext** — genau das, was man will. Sie lassen sich daher nur dort lesen, wo
der Schlüsselstrom schon aus anderen (bekannten) Paketen rekonstruiert ist. Reicht ein Firmware-Chunk über diese Länge
hinaus (bei MTU 247 bis ~240 Byte je Paket), bleibt der Rest des Chunks **unlesbar**. Das ist die harte Grenze gegenüber
dem Start/Stopp-Fall, wo der Klartext kurz und ratbar ist.

### Firmware mitschneiden — Bewertung

- **Übertragungsweg unbekannt (unbestätigt), aber BLE wahrscheinlich.** Der Nutzer berichtet (2026-12-11), dass sich in der
  Plaud-App für dieses Gerät **kein WLAN aktivieren** lässt (weder Schnelltransfer-Hotspot noch „Sync in idle“). Damit gibt
  es keinen WLAN-Weg Gerät↔Handy, und ein Firmware-Push vom Handy aufs Gerät liefe über **BLE** (DFU/OTA). Achtung: Das Handy
  **lädt die Firmware vorher aus Plauds Cloud über sein eigenes Internet** (Handy-WLAN/Mobilfunk), unabhängig vom Gerät-WLAN;
  „BLE-Weg“ meint nur die Strecke Handy→Gerät. Zwei plausible Wege für diese Strecke:
  1. **Über BLE** (DFU/OTA in Chunks, Befehle 50/51 „Firmware-Update“ laut [PD], Nutzdaten dort unbekannt). Dann stünden
     die Chunks im `.pklg`, aber nur bis zur rekonstruierten Schlüsselstrom-Länge lesbar (siehe oben). Außerdem wäre BLE
     für mehrere MB quälend langsam (am eigenen Gerät ~4,4 kB/s beobachtet → Minuten bis Stunden), was gegen BLE spricht.
  2. **Über WLAN-Schnelltransfer** (Hotspot + WebSocket, ~10× schneller, [PD]/[SDK]). Dann enthält der BLE-Mitschnitt nur
     den **Auslöser/Handshake** (Version, SSID/Passwort, Framing), **nicht die Firmware-Nutzdaten** — die laufen über den
     WebSocket, verschlüsselt mit einem aus der BLE-Sitzung abgeleiteten Schlüssel. Diesen Schlüssel liefert der
     Nonce-Trick **nicht** (er gibt den Schlüssel*strom*, nicht den Schlüssel), also bleibt die WLAN-Nutzlast zu.
- **Praktisch nutzbar ist der Mitschnitt trotzdem**, aber begrenzt: Er zeigt, **wie** ein Update anläuft — welche Befehle
  (vermutlich 50/51), welche Versions-/Längenangaben, welcher Weg (BLE vs. WLAN). Das Protokoll des Updates lässt sich so
  **teilweise rekonstruieren**; die vollständige Firmware-Binärdatei zuverlässig daraus zu gewinnen ist **unwahrscheinlich**.
- **Einfacherer Weg zur Firmware-Datei:** Beim Update lädt die Plaud-App die Firmware zuerst **aus Plauds Cloud** (HTTPS)
  aufs Handy und schiebt sie dann aufs Gerät. Der natürliche Abgriff ist daher der **HTTPS-Download** (TLS-MITM am Handy,
  eigenes Zertifikat), nicht der BLE-Mitschnitt — anderer Aufwand, andere Methode. Zudem haben Dritte Plaud-Firmware schon
  extrahiert und analysiert ([PD] `firmware-research/`); für reine Analyse lohnt ein Blick dorthin vor eigenem Abgriff.
- **Regeln:** Die Firmware-Binärdatei gehört **nicht ins öffentliche Repo** (Urheberrecht, Signaturen). Befunde hier nur
  ohne Seriennummern/Token/Signaturen festhalten.

### „Root“ / voller Gerätezugriff — Bewertung

- **Keine Quelle nennt einen Debug-, Service-, Shell- oder „Root“-Befehl.** Die bekannte Befehlstabelle ([PD], NotePin-S
  1.2.7) ist abgeschlossen: Status (3), Speicher (6), WLAN (10/14/15/18/21), Aufnahmesteuerung (20–23), 24/25,
  Löschen (30), Markierung (38), Firmware-Update (50/51), Einstellungen (101–104/107–109), „Wo ist?“ (128), Einstellung
  lesen/schreiben (8). Ein frei lesender/schreibender Speicherzugriff oder eine Kommandozeile ist **nicht dabei**.
- **„Root“ passt konzeptionell nicht.** Der Rekorder ist ein eingebettetes Gerät (BT-SoC, RTOS/kleines Linux), kein
  Android. Es gibt kein Konto und keine Shell, auf die man „Root“ bekäme. Voller Zugriff hieße: eigene Firmware aufspielen
  oder einen Hardware-Debug-Weg nutzen.
- **Eigene Firmware ist durch Signatur gesperrt (sehr wahrscheinlich).** Das Gerät kennt Plauds RSA-Schlüssel (Unlock über
  Plaud-Signatur, Ablauf Schritt 1). Befehle 50/51 prüfen mit hoher Wahrscheinlichkeit eine Signatur; ohne Plauds
  Signierschlüssel lässt sich **kein eigenes Image aufspielen** → kein Root über ein manipuliertes Update.
- **Realistische, aber aufwendige Wege (außerhalb von BLE):** Firmware extrahieren und offline analysieren, dann nach einer
  Schwachstelle suchen; oder ein **Hardware-Debug-Interface** (UART/JTAG/SWD auf der Platine) bzw. die **USB-Service-Schnittstelle**
  ([PD] `USB-WIFI-RE-…`) nutzen. Das ist physischer Zugriff und Reverse Engineering, kein fertiger Befehl, und von keiner
  Quelle als offener Zugang belegt.
- **Fazit:** Für **Interoperabilität** (Aufnahmen lesen, Aufnahme steuern, Auto-Übertragung schalten) reicht BLE und ist
  umgesetzt. Einen **„Root“-Zugang per BLE-Befehl gibt es nach heutigem Stand nicht**; der Weg dahin führte über
  Firmware-Extraktion und Hardware/USB, mit offenem Ausgang.

### Offen / als Nächstes (falls gewünscht)

- [ ] Ein Firmware-Update in der Plaud-App anstoßen, Zeiten notieren, Sysdiagnose ziehen, `.pklg` sichten: Kommen 50/51
      und läuft die Nutzlast über BLE oder WLAN? (Nur Erkenntnis, kein Nachbau — Firmware bleibt lokal.)
- [ ] Prüfen, ob Befehl 50/51 eine Version/Signatur voranstellt (Signaturpflicht bestätigen).

## Am eigenen Gerät zu prüfen

- [ ] Advertisement: Projekt, Seriennummer-Präfix, Protokollversion der Flow Edition
- [ ] Bluetooth-Unlock mit Signatur und Schlüssel aus der Einrichtung
- [ ] Liste und Download, inklusive langer Aufnahmen und Fortsetzen nach Abbruch
- [ ] Segmentgröße und Kanäle im Header
- [ ] Prüfwert in Befehl 29
