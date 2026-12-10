package de.offscribe.core.speakers

/**
 * The user's own voice profile (E-028): the user reads a short text aloud once, the app finds the speakers in that
 * audio like in any recording, and the voice goes into the voice print of the person marked as "you"
 * ([SpeakerDatabase.ownSpeakerId]). From then on the user is suggested in recordings like any known person, and a
 * confident match for the own voice is shown with the name right away ([SpeakerReview.label]).
 *
 * Pure logic; the apps record the microphone, run the diarization and store the database.
 */
object OwnVoice {
    /** Recording length the screen aims for; the progress bar is full here. */
    const val TARGET_SECONDS = 30

    /** "Fertig" is offered from here on. */
    const val MIN_RECORDING_SECONDS = 20

    /** The recording stops by itself here. */
    const val MAX_RECORDING_SECONDS = 60

    /**
     * Speech the profile needs at least. Above [RecognitionPolicy.CONFIDENT_SPEECH_SECONDS], so the start of the
     * voice print is a cluster the benchmark recognizes reliably (whole clusters 0.73–0.89, docs/benchmark.md).
     */
    const val MIN_SPEECH_SECONDS = 12.0

    /** Consent note stored with the own voice: the user gives it by recording themselves. */
    const val CONSENT_NOTE = "Eigene Stimme, selbst eingesprochen"

    /**
     * Text to read aloud: about 30 s at a calm pace, everyday words with many different sounds, nothing personal.
     */
    const val READING_TEXT =
        "Heute ist ein ganz normaler Tag. Am Morgen trinke ich einen Kaffee und schaue kurz aufs Wetter: " +
            "Es soll sonnig werden, am Nachmittag vielleicht ein paar Wolken. Danach gehe ich die Termine der Woche durch. " +
            "Am Montag treffen wir uns im Büro, am Mittwoch spreche ich mit zwei Kunden, und am Freitag " +
            "fahren wir gemeinsam zur Messe nach Köln. Zwischendurch zähle ich bis zehn: eins, zwei, drei, vier, " +
            "fünf, sechs, sieben, acht, neun, zehn. Zum Schluss noch ein Satz mit vielen Lauten: " +
            "Zwölf Boxkämpfer jagen Viktor quer über den großen Sylter Deich."

    /** What the diarization of the read-aloud audio says. */
    sealed interface Check {
        /** One voice with enough speech: [cluster] becomes (part of) the voice print. */
        class Ok(val cluster: VoiceCluster) : Check

        /** Too little speech was found, e.g. stopped early, too quiet or too far from the phone. */
        class TooLittleSpeech(val speechSeconds: Double) : Check

        /** More than one person spoke long enough: the profile would mix voices. */
        data object SeveralVoices : Check

        /** The speaker model gave no usable embedding. */
        data object NoVoice : Check
    }

    /**
     * Checks the speakers found in the read-aloud audio. Speakers under [DiarizationSettings.MIN_SPEAKER_SECONDS]
     * were already joined to the main voice by [RecordingSpeakers.result], which keeps the main voice's embedding,
     * so short background noise does not change the profile. A second speaker that remains spoke at least that long.
     */
    fun check(diarization: RecordingDiarization): Check {
        val withVoice = diarization.speakers.filter { it.embedding != null }
        if (withVoice.isEmpty()) {
            val speech = diarization.speakers.sumOf { it.speechSeconds }
            return if (speech < MIN_SPEECH_SECONDS) Check.TooLittleSpeech(speech) else Check.NoVoice
        }
        if (withVoice.size > 1) return Check.SeveralVoices
        val main = withVoice.single()
        if (main.speechSeconds < MIN_SPEECH_SECONDS) return Check.TooLittleSpeech(main.speechSeconds)
        return Check.Ok(VoiceCluster(main.key, main.embedding!!, main.speechSeconds))
    }

    /** Short German text for a check that failed, or null for [Check.Ok]. */
    fun problem(check: Check): String? = when (check) {
        is Check.Ok -> null
        is Check.TooLittleSpeech ->
            "Es war zu wenig Sprache zu hören (${check.speechSeconds.toInt()} von ${MIN_SPEECH_SECONDS.toInt()} Sekunden). " +
                "Lies den ganzen Text in normaler Lautstärke vor und halte das Handy etwas näher."
        Check.SeveralVoices ->
            "Es waren mehrere Stimmen zu hören. Such dir einen ruhigen Ort, an dem nur du sprichst, und versuch es noch einmal."
        Check.NoVoice -> "Die Stimme ließ sich nicht auswerten. Versuch es bitte noch einmal."
    }

    /**
     * Saves the own voice: [speakerId] is the person the user chose (null creates a new person named [name]).
     * The person gets the consent [CONSENT_NOTE] if it has none and becomes [SpeakerDatabase.ownSpeakerId].
     * Recording again for the person who already is the own voice replaces the voice print, so a bad first try is
     * gone; for a person who was not yet the own voice, the reading is added to what earlier recordings taught.
     * A different person who was the own voice before loses its voice print (and the consent, if it was the own one),
     * because two people with one voice would compete for every suggestion. Returns the person.
     */
    @Throws(IllegalArgumentException::class, NoSuchElementException::class)
    fun enroll(db: SpeakerDatabase, speakerId: Long?, name: String, cluster: VoiceCluster, nowMillis: Long): SpeakerProfile {
        val consent = Consent(nowMillis, CONSENT_NOTE)
        // Two people with the same voice would compete for every suggestion: the former "you" loses the voice print.
        db.ownSpeakerId?.takeIf { it != speakerId }?.let { former ->
            forget(db, former, nowMillis)
            db.ownSpeakerId = null
        }
        val person = if (speakerId == null) {
            db.addSpeaker(name, consent, nowMillis)
        } else {
            val existing = db.speaker(speakerId) ?: throw NoSuchElementException("No speaker with ID $speakerId")
            if (existing.name != name.trim()) db.rename(speakerId, name, nowMillis)
            if (existing.consent == null) db.giveConsent(speakerId, consent, nowMillis)
            if (db.ownSpeakerId == speakerId) db.resetVoicePrint(speakerId, nowMillis)
            db.speaker(speakerId)!!
        }
        db.confirm(cluster, person.id, nowMillis)
        db.ownSpeakerId = person.id
        return db.speaker(person.id)!!
    }

    /**
     * "Stimme löschen": deletes the own voice print and the consent that came with recording it; the person and its
     * name stay for the transcripts, but no longer count as "you".
     */
    @Throws(NoSuchElementException::class)
    fun remove(db: SpeakerDatabase, nowMillis: Long) {
        val id = db.ownSpeakerId ?: return
        forget(db, id, nowMillis)
        db.ownSpeakerId = null
    }

    /**
     * The voice print goes; consent only if it came from recording the own voice. Consent the person gave in
     * another way (e.g. noted when naming them in a recording) is not this feature's to withdraw.
     */
    private fun forget(db: SpeakerDatabase, id: Long, nowMillis: Long) {
        if (db.speaker(id)?.consent?.note == CONSENT_NOTE) db.revokeConsent(id, nowMillis) else db.resetVoicePrint(id, nowMillis)
    }

    /**
     * Whether [known] is a confident match of the user's own voice: shown with the name alone instead of
     * "S1 (Name?)" ([SpeakerReview.label], [SpeakerLabels.of]). Still only a suggestion.
     */
    fun isRecognized(known: Suggestion.Known, db: SpeakerDatabase): Boolean =
        known.speakerId == db.ownSpeakerId && known.strength == MatchStrength.CONFIDENT

    /** Line on the own voice card, e.g. "Offscribe erkennt dich als Maxim. Zuletzt geändert am 10.12.2026." */
    fun status(own: SpeakerProfile?, formatDate: (Long) -> String): String = when {
        own == null -> "Sprich einmal etwa 30 Sekunden. Danach erkennt Offscribe dich in Aufnahmen von selbst."
        own.voicePrint == null -> "${own.name}: Deine Stimme fehlt noch. Sprich sie neu ein, damit Offscribe dich erkennt."
        else -> "Offscribe erkennt dich als ${own.name}. Zuletzt geändert am ${formatDate(own.updatedAtMillis)}."
    }
}
