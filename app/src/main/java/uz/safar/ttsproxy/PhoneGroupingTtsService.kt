package uz.safar.ttsproxy

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import java.util.Locale

/**
 * TTS proxy engine: groups phone number digits into readable blocks before
 * synthesizing speech with RHVoice's engine directly in this process (see
 * [InProcessRHVoiceEngine]) - no separately-installed RHVoice app required,
 * no network access needed. Voice data is bundled in assets and extracted to
 * internal storage on first run by [VoiceDataInstaller].
 */
class PhoneGroupingTtsService : TextToSpeechService() {

    private data class VoiceDef(val name: String, val locale: Locale, val rhvoiceProfile: String)

    companion object {
        private const val TAG = "PhoneGroupingTts"
        // How many words the very first synthesized chunk is capped at, to get
        // audio playing as fast as possible. Lower = faster start but choppier
        // prosody on the first fragment; higher = smoother but slower start.
        private const val FIRST_CHUNK_MAX_WORDS = 4

        // Must match the <voice android:name="..."/> entries in res/xml/tts_engine.xml.
        // "uzb" and "rus" are the primary/default voice per language (what a
        // client gets when it asks for the language without naming a specific
        // voice); the "-islom"/"-tatyana" entries are the alternate voice for
        // the same language, selectable by exact voice name.
        private val VOICES = listOf(
            VoiceDef("uzb", Locale("uz"), "Dilnavoz"),
            VoiceDef("uzb-islom", Locale("uz"), "Islom"),
            VoiceDef("rus", Locale("ru"), "Aleksandr"),
            VoiceDef("rus-tatyana", Locale("ru"), "Tatyana"),
        )
        private val DEFAULT_VOICE = VOICES[0]
        private val RUSSIAN_LOCALE = VOICES.first { it.name == "rus" }.locale

        private fun findVoice(code: String?): VoiceDef? {
            if (code.isNullOrBlank()) return null
            val normalized = code.trim().lowercase(Locale.ROOT)
            return VOICES.firstOrNull {
                it.name == normalized ||
                    it.locale.language.equals(normalized, ignoreCase = true) ||
                    runCatching { it.locale.isO3Language }.getOrNull()?.equals(normalized, ignoreCase = true) == true
            }
        }
    }

    private lateinit var rhvoiceEngine: InProcessRHVoiceEngine
    @Volatile private var engineReady = false
    @Volatile private var stopRequested = false
    @Volatile private var activeVoice: VoiceDef = DEFAULT_VOICE

    override fun onCreate() {
        super.onCreate()
        val voiceDirs = VoiceDataInstaller.ensureInstalled(this)
        if (voiceDirs.isEmpty()) {
            Log.e(TAG, "No voice data available (bundled assets missing or extraction failed) - synthesis will fail")
        }
        rhvoiceEngine = InProcessRHVoiceEngine(
            configDirPath = filesDir.resolve("rhvoice-config").apply { mkdirs() }.absolutePath,
            voiceDataPaths = voiceDirs.map { it.absolutePath },
            packageClientPath = filesDir.resolve("rhvoice-pkgclient").apply { mkdirs() }.absolutePath,
        )
        engineReady = rhvoiceEngine.ensureInitialized()
        if (!engineReady) {
            Log.e(TAG, "In-process RHVoice engine failed to initialize")
        } else {
            Log.i(TAG, "In-process RHVoice engine ready, voices available: ${rhvoiceEngine.getVoices().map { it.name }}")
        }
    }

    override fun onDestroy() {
        if (::rhvoiceEngine.isInitialized) {
            runCatching { rhvoiceEngine.shutdown() }
        }
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // Legacy language-based API (still required, always invoked on API 21+
    // for clients that haven't migrated to the Voice API).
    // ---------------------------------------------------------------------

    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int {
        return if (findVoice(lang) != null) TextToSpeech.LANG_AVAILABLE else TextToSpeech.LANG_NOT_SUPPORTED
    }

    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int {
        val voice = findVoice(lang) ?: return TextToSpeech.LANG_NOT_SUPPORTED
        activeVoice = voice
        return TextToSpeech.LANG_AVAILABLE
    }

    override fun onGetLanguage(): Array<String> = try {
        val locale = activeVoice.locale
        arrayOf(locale.isO3Language, locale.isO3Country, "")
    } catch (e: Exception) {
        Log.w(TAG, "Failed to resolve ISO3 locale, falling back to Uzbek", e)
        arrayOf("uzb", "", "")
    }

    // ---------------------------------------------------------------------
    // Modern Voice-based API.
    // ---------------------------------------------------------------------

    override fun onGetVoices(): MutableList<Voice> =
        VOICES.map { v ->
            Voice(
                v.name,
                v.locale,
                Voice.QUALITY_NORMAL,
                Voice.LATENCY_NORMAL,
                /* requiresNetworkConnection = */ false,
                emptySet()
            )
        }.toMutableList()

    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String =
        findVoice(lang)?.name ?: DEFAULT_VOICE.name

    override fun onIsValidVoiceName(voiceName: String?): Int =
        if (VOICES.any { it.name == voiceName }) TextToSpeech.SUCCESS else TextToSpeech.ERROR

    override fun onLoadVoice(voiceName: String?): Int {
        val voice = VOICES.firstOrNull { it.name == voiceName } ?: return TextToSpeech.ERROR
        activeVoice = voice
        return TextToSpeech.SUCCESS
    }

    override fun onStop() {
        stopRequested = true
    }

    // ---------------------------------------------------------------------
    // Text pre-processing.
    // ---------------------------------------------------------------------

    /** Apostrophe-like characters used to write the Uzbek digraph letters
     *  gʻ/oʻ - different keyboards/fonts use different code points for these. */
    private val UZBEK_DIGRAPH_MARKS = setOf('\'', '\u2018', '\u2019', '\u02BB', '\u02BC', '`')

    /** Quote/bracket/punctuation characters some screen readers or keyboard
     *  layouts wrap around an announced key (e.g. "«A»", "\"A\"", "A."). These
     *  are stripped before single-letter detection so the wrapping itself
     *  doesn't prevent the Russian-voice routing below. Deliberately excludes
     *  UZBEK_DIGRAPH_MARKS, since an apostrophe-like character can be a
     *  meaningful part of the letter itself (gʻ/oʻ), not just wrapping. */
    private val ANNOUNCEMENT_WRAPPER_CHARS =
        setOf('"', '«', '»', '\u201C', '\u201D', '\u2039', '\u203A', '.', ',', ':', ';', '!', '?', '(', ')', '[', ']', '{', '}')

    private fun stripAnnouncementWrapping(word: String): String =
        word.trim { it in ANNOUNCEMENT_WRAPPER_CHARS }

    /** True if [word] is a single Uzbek "letter" for keyboard-announcement purposes:
     *  either one plain letter, or a letter immediately followed by an apostrophe-like
     *  mark (the gʻ/oʻ digraphs, which are two Unicode code points but one letter). */
    private fun isKeyboardLetterUnit(word: String): Boolean {
        if (word.length == 1) return word[0].isLetter()
        if (word.length == 2) return word[0].isLetter() && word[1] in UZBEK_DIGRAPH_MARKS
        return false
    }

    /**
     * True if [text] is a screen reader's "you're touching key X" keyboard
     * announcement: either just one letter ("A", "gʻ"), or TalkBack's capital-letter
     * form "Katta <letter>" ("Katta A", "Katta Gʻ"). Requires the literal word
     * "Katta" so it doesn't misfire on ordinary two-word text. Each word is
     * stripped of wrapping punctuation first (see ANNOUNCEMENT_WRAPPER_CHARS),
     * so a quoted/bracketed announcement like "«A»" is still recognized.
     */
    private fun isSingleLetterAnnouncement(text: String): Boolean {
        val words = text.trim().split(Regex("\\s+"))
            .map { stripAnnouncementWrapping(it) }
            .filter { it.isNotEmpty() }
        return when (words.size) {
            1 -> isKeyboardLetterUnit(words[0])
            2 -> words[0].equals("Katta", ignoreCase = true) && isKeyboardLetterUnit(words[1])
            else -> false
        }
    }

    /** True if [text] contains any Cyrillic-script character (U+0400-U+04FF), used
     *  to detect Russian text embedded in an otherwise Uzbek/Latin utterance. */
    private fun containsCyrillic(text: String): Boolean = text.any { it.code in 0x0400..0x04FF }

    private fun groupPhoneNumbers(text: String): String {
        var result = text
        // +998 followed by 9 digits -> +998 XX XXX XX XX
        result = Regex("(?<!\\d)\\+998(\\d{2})(\\d{3})(\\d{2})(\\d{2})(?!\\d)").replace(result) { match ->
            withLetterBoundarySpacing(result, match, "+998 ${match.groupValues[1]} ${match.groupValues[2]} ${match.groupValues[3]} ${match.groupValues[4]}")
        }
        // bare 9-digit local numbers -> XX XXX XX XX
        result = Regex("(?<!\\d)(\\d{2})(\\d{3})(\\d{2})(\\d{2})(?!\\d)").replace(result) { match ->
            withLetterBoundarySpacing(result, match, "${match.groupValues[1]} ${match.groupValues[2]} ${match.groupValues[3]} ${match.groupValues[4]}")
        }
        return result
    }

    /**
     * If a matched phone-number run is glued directly to a letter on either side
     * (no whitespace/punctuation separator, e.g. "tel901234567gacha"), inserts a
     * space at that edge. Otherwise the grouped digits stay fused to the letter
     * (e.g. "tel90" or "67ga") and RHVoice mispronounces them as one token.
     */
    private fun withLetterBoundarySpacing(source: String, match: MatchResult, core: String): String {
        val precededByLetter = match.range.first > 0 && source[match.range.first - 1].isLetter()
        val followedByLetter = match.range.last + 1 < source.length && source[match.range.last + 1].isLetter()
        return buildString {
            if (precededByLetter) append(' ')
            append(core)
            if (followedByLetter) append(' ')
        }
    }

    /**
     * Splits text at sentence/clause punctuation so the first chunk can be
     * synthesized and streamed quickly instead of waiting on the whole utterance.
     *
     * The very first chunk is further capped to a few words (FIRST_CHUNK_MAX_WORDS).
     * Without this, a long first sentence with no early punctuation would force the
     * user to wait for the *entire* sentence to be synthesized before any audio
     * plays. Shrinking only the first piece gets sound out almost immediately,
     * while later chunks stay at normal (punctuation-based) size so we don't pay
     * per-call RHVoice overhead many times over for the rest of the text.
     */
    private fun splitIntoChunks(text: String): List<String> {
        val parts = text.split(Regex("(?<=[.!?;:,])\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (parts.isEmpty()) return listOf(text).filter { it.isNotEmpty() }

        val first = parts[0]
        val firstWords = first.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (firstWords.size <= FIRST_CHUNK_MAX_WORDS) return parts

        val head = firstWords.take(FIRST_CHUNK_MAX_WORDS).joinToString(" ")
        val tail = firstWords.drop(FIRST_CHUNK_MAX_WORDS).joinToString(" ")
        return buildList {
            add(head)
            if (tail.isNotEmpty()) add(tail)
            addAll(parts.drop(1))
        }
    }

    // ---------------------------------------------------------------------
    // Synthesis.
    // ---------------------------------------------------------------------

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        stopRequested = false

        if (!engineReady) {
            Log.e(TAG, "RHVoice engine is not ready, cannot synthesize")
            callback.error()
            return
        }

        val rawText = request.charSequenceText.toString()

        val requestedBaseVoice = applyRequestSettings(request)
        val rate = if (request.speechRate > 0) request.speechRate / 100.0 else 1.0
        val pitch = if (request.pitch > 0) request.pitch / 100.0 else 1.0

        // User-selectable per-script voice (see VoicePreferences / MainActivity's
        // voice-selection buttons), falling back to the built-in defaults if the
        // saved name somehow doesn't match a real voice anymore.
        val cyrillicVoice = VOICES.firstOrNull { it.name == VoicePreferences.getCyrillicVoice(this) }
            ?: VOICES.first { it.locale == RUSSIAN_LOCALE }
        val latinVoice = VOICES.firstOrNull { it.name == VoicePreferences.getLatinVoice(this) }
            ?: DEFAULT_VOICE

        // A screen reader announces individual keys while the user explores a
        // keyboard by touch (e.g. "A", "B", "V"...) as single-character
        // utterances. Route those straight to the (user-chosen) Cyrillic voice
        // regardless of whether the letter itself is Latin or Cyrillic, or which
        // keyboard layout is active - this is specifically for that key-by-key
        // case, not for normal single-letter words that happen to occur in
        // running text.
        val isLetterAnnouncement = isSingleLetterAnnouncement(rawText)
        val baseVoice = if (isLetterAnnouncement) {
            cyrillicVoice
        } else {
            requestedBaseVoice
        }
        Log.d(TAG, "onSynthesizeText: text='$rawText' isLetterAnnouncement=$isLetterAnnouncement baseVoice=${baseVoice.name}")

        // Chunk the RAW text first: an ungrouped phone number has no internal
        // whitespace, so it's treated as a single "word" and can never be cut
        // in half by the word-count cap below. Only after chunking do we insert
        // the spaces that group its digits - otherwise those spaces themselves
        // could fall right at a chunk boundary and split the number apart.
        val chunks = splitIntoChunks(rawText).map { groupPhoneNumbers(it) }
        if (chunks.isEmpty()) {
            callback.error()
            return
        }

        var started = false
        var callbackStarted = false

        for ((index, chunk) in chunks.withIndex()) {
            if (stopRequested) break

            // Within one punctuation chunk, Latin and Cyrillic words can still be
            // mixed (e.g. "Salom, привет do'stim"). Split further into runs of
            // consecutive same-script words so each run gets its own voice.
            // Digit-only "words" (like an already-grouped phone number's "90",
            // "123"...) carry no script of their own, so they merge into whatever
            // run they're adjacent to instead of forcing a break - this keeps a
            // phone number intact as one synthesis call, same as before.
            for (segment in splitByScript(chunk)) {
                if (stopRequested) break
                val text = segment.text
                if (text.isBlank()) continue

                val segmentVoice = if (segment.hasCyrillic) cyrillicVoice else (if (baseVoice.locale.language == "uz") latinVoice else baseVoice)
                Log.d(TAG, "  segment='$text' hasCyrillic=${segment.hasCyrillic} -> voice=${segmentVoice.name}")

                if (!callbackStarted) {
                    callback.start(InProcessRHVoiceEngine.SAMPLE_RATE, AudioFormat.ENCODING_PCM_16BIT, 1)
                    callbackStarted = true
                }

                try {
                    if (rhvoiceEngine.speak(text, segmentVoice.rhvoiceProfile, rate, pitch, callback)) {
                        started = true
                    } else {
                        Log.w(TAG, "Segment '$text' produced no usable audio, skipping")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to synthesize segment '$text'", e)
                }
            }
        }

        if (!started) {
            callback.error()
        } else {
            callback.done()
        }
    }

    private data class ScriptSegment(val text: String, val hasCyrillic: Boolean)

    /**
     * Splits [chunk] into runs of consecutive whitespace-separated words that
     * share the same script (Cyrillic vs. not), so mixed-script text gets routed
     * to the right voice word-by-word rather than one voice for the whole chunk.
     * A digit-only word has no script of its own and simply extends the current
     * run, so a formatted phone number's digit groups never get split apart.
     */
    private fun splitByScript(chunk: String): List<ScriptSegment> {
        val words = chunk.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()

        val segments = mutableListOf<ScriptSegment>()
        val current = StringBuilder()
        var currentIsCyrillic: Boolean? = null

        fun flush() {
            if (current.isNotEmpty()) {
                segments.add(ScriptSegment(current.toString(), currentIsCyrillic ?: false))
                current.clear()
            }
        }

        for (word in words) {
            val wordHasCyrillic = containsCyrillic(word)
            val wordHasLetters = word.any { it.isLetter() }
            // Digit/punctuation-only words don't belong to a script - keep them
            // attached to whatever run is already open instead of starting a new one.
            val belongsToCurrentRun = !wordHasLetters || currentIsCyrillic == null || currentIsCyrillic == wordHasCyrillic
            if (!belongsToCurrentRun) {
                flush()
            }
            if (current.isNotEmpty()) current.append(' ')
            current.append(word)
            if (wordHasLetters) currentIsCyrillic = wordHasCyrillic
        }
        flush()
        return segments
    }

    /** Resolves the requested voice from the request's voice name or language.
     *  Returns the resolved [VoiceDef], used as the fallback for non-Cyrillic chunks. */
    private fun applyRequestSettings(request: SynthesisRequest): VoiceDef {
        val requestedVoice = findVoice(request.voiceName) ?: findVoice(request.language)
        val target = requestedVoice ?: activeVoice
        activeVoice = target
        return target
    }
}
