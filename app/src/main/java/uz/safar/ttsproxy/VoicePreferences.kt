package uz.safar.ttsproxy

import android.content.Context

/**
 * Lets the user pick which voice handles Cyrillic-script text vs
 * Latin-script text, independent of whichever voice/language the calling
 * app originally requested. Read by [PhoneGroupingTtsService] on every
 * synthesis call, written by [MainActivity]'s voice-selection buttons.
 */
object VoicePreferences {
    private const val PREFS_NAME = "voice_prefs"
    private const val KEY_CYRILLIC_VOICE = "cyrillic_voice"
    private const val KEY_LATIN_VOICE = "latin_voice"

    // Must be names from PhoneGroupingTtsService's VOICES list.
    const val DEFAULT_CYRILLIC_VOICE = "rus-tatyana"
    const val DEFAULT_LATIN_VOICE = "uzb"

    // The two choices offered for each script, in cycle order.
    val CYRILLIC_CHOICES = listOf("rus-tatyana", "rus")
    val LATIN_CHOICES = listOf("uzb", "uzb-islom")

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getCyrillicVoice(context: Context): String =
        prefs(context).getString(KEY_CYRILLIC_VOICE, DEFAULT_CYRILLIC_VOICE) ?: DEFAULT_CYRILLIC_VOICE

    fun getLatinVoice(context: Context): String =
        prefs(context).getString(KEY_LATIN_VOICE, DEFAULT_LATIN_VOICE) ?: DEFAULT_LATIN_VOICE

    /** Cycles to the next choice in [CYRILLIC_CHOICES] and saves it. Returns the new value. */
    fun cycleCyrillicVoice(context: Context): String {
        val current = getCyrillicVoice(context)
        val next = CYRILLIC_CHOICES[(CYRILLIC_CHOICES.indexOf(current) + 1) % CYRILLIC_CHOICES.size]
        prefs(context).edit().putString(KEY_CYRILLIC_VOICE, next).apply()
        return next
    }

    /** Cycles to the next choice in [LATIN_CHOICES] and saves it. Returns the new value. */
    fun cycleLatinVoice(context: Context): String {
        val current = getLatinVoice(context)
        val next = LATIN_CHOICES[(LATIN_CHOICES.indexOf(current) + 1) % LATIN_CHOICES.size]
        prefs(context).edit().putString(KEY_LATIN_VOICE, next).apply()
        return next
    }
}
