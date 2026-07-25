package uz.safar.ttsproxy

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * Ilovaning ko'rinadigan (launcher) ekrani. PhoneGroupingTtsService o'zi
 * hech qanday UI'ga ega emas (u faqat tizim nutq mexanizmi sifatida
 * fonda ishlaydi), shuning uchun bu Activity ilova nima ekanini
 * tushuntiradi va uni standart nutq mexanizmi qilib tanlashga yordam
 * beradi.
 *
 * MUHIM: Android'da ilova o'zini dasturiy ravishda standart TTS
 * mexanizmi qilib o'rnata olmaydi - bu doim foydalanuvchining o'zi
 * tizim sozlamalaridan qo'lda tanlashi shart (xavfsizlik cheklovi).
 * Shuning uchun bu ekran faqat sozlamalar sahifasini ochib, tanlashni
 * osonlashtiradi.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var crashText: TextView
    private lateinit var cyrillicVoiceButton: Button
    private lateinit var latinVoiceButton: Button
    private var promptShownThisLaunch = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        crashText = findViewById(R.id.crashText)
        cyrillicVoiceButton = findViewById(R.id.cyrillicVoiceButton)
        latinVoiceButton = findViewById(R.id.latinVoiceButton)
        val openSettingsButton = findViewById<Button>(R.id.openSettingsButton)
        val checkRhvoiceButton = findViewById<Button>(R.id.checkRhvoiceButton)

        openSettingsButton.setOnClickListener { openTtsSettings() }
        checkRhvoiceButton.setOnClickListener { checkRhvoiceInstalled() }

        cyrillicVoiceButton.setOnClickListener {
            VoicePreferences.cycleCyrillicVoice(this)
            refreshVoiceButtons()
        }
        latinVoiceButton.setOnClickListener {
            VoicePreferences.cycleLatinVoice(this)
            refreshVoiceButtons()
        }

        showCrashIfAny()
        refreshVoiceButtons()
    }

    /** Agar oldingi ishga tushishda kutilmagan xato (crash) bo'lgan bo'lsa,
     *  uni to'g'ridan-to'g'ri ekranda ko'rsatadi (nusxa olish uchun matn
     *  tanlab bo'ladi) - kompyuter yoki adb kerak emas. */
    private fun showCrashIfAny() {
        val crash = CrashLoggerApplication.readLastCrash(this)
        if (crash != null) {
            crashText.text = getString(R.string.last_crash_prefix, crash)
            crashText.visibility = View.VISIBLE
            crashText.setOnLongClickListener {
                CrashLoggerApplication.clearLastCrash(this)
                crashText.visibility = View.GONE
                Toast.makeText(this, R.string.crash_cleared_toast, Toast.LENGTH_SHORT).show()
                true
            }
        } else {
            crashText.visibility = View.GONE
        }
    }

    private fun voiceDisplayName(voiceName: String): String = when (voiceName) {
        "rus-tatyana" -> "Tatyana"
        "rus" -> "Aleksandr"
        "uzb" -> "Dilnavoz"
        "uzb-islom" -> "Islom"
        else -> voiceName
    }

    private fun refreshVoiceButtons() {
        cyrillicVoiceButton.text = getString(
            R.string.cyrillic_voice_button,
            voiceDisplayName(VoicePreferences.getCyrillicVoice(this))
        )
        latinVoiceButton.text = getString(
            R.string.latin_voice_button,
            voiceDisplayName(VoicePreferences.getLatinVoice(this))
        )
    }

    override fun onResume() {
        super.onResume()
        val isDefault = refreshStatus()

        // Ilovaga har kirganda (onCreate/onResume birinchi marta) hali
        // standart mexanizm qilib tanlanmagan bo'lsa - so'raymiz. Faqat
        // shu "launch" davomida bir marta (masalan sozlamalarga o'tib
        // qaytganda qayta-qayta chiqavermasligi uchun).
        if (!isDefault && !promptShownThisLaunch) {
            promptShownThisLaunch = true
            showSetDefaultPrompt()
        }
    }

    /** Tizimning hozirgi standart TTS mexanizmini o'qiydi va uni shu
     *  ilova bilan solishtiradi. true - agar bu ilova allaqachon standart
     *  bo'lsa. */
    private fun refreshStatus(): Boolean {
        val defaultEngine = try {
            Settings.Secure.getString(contentResolver, Settings.Secure.TTS_DEFAULT_SYNTH)
        } catch (e: Exception) {
            null
        }
        val isDefault = defaultEngine == packageName
        statusText.text = getString(
            if (isDefault) R.string.status_is_default else R.string.status_not_default
        )
        return isDefault
    }

    private fun showSetDefaultPrompt() {
        AlertDialog.Builder(this)
            .setTitle(R.string.dialog_title)
            .setMessage(R.string.dialog_message)
            .setPositiveButton(R.string.dialog_positive) { _, _ -> openTtsSettings() }
            .setNegativeButton(R.string.dialog_negative, null)
            .setCancelable(true)
            .show()
    }

    /** Tizimning "Nutqni sintez qilish" (Text-to-Speech) sozlamalar
     *  sahifasini ochadi - foydalanuvchi shu yerdan standart mexanizmni
     *  qo'lda tanlaydi (dasturiy yo'l bilan tanlab bo'lmaydi).
     *
     *  Bu ekranni ochish uchun ochiq (public) SDK konstantasi mavjud
     *  emas - "com.android.settings.TTS_SETTINGS" tizim sozlamalari
     *  ilovasining o'zida qattiq yozilgan (hardcoded), lekin barcha
     *  Android versiyalarida shu nom bilan ishlaydi. */
    private fun openTtsSettings() {
        try {
            startActivity(
                Intent("com.android.settings.TTS_SETTINGS").apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
            )
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, R.string.toast_no_tts_settings, Toast.LENGTH_LONG).show()
        }
    }

    private fun checkRhvoiceInstalled() {
        val voiceDirs = VoiceDataInstaller.ensureInstalled(this)
        if (voiceDirs.isNotEmpty()) {
            Toast.makeText(
                this,
                getString(R.string.rhvoice_ready_toast, voiceDirs.size),
                Toast.LENGTH_SHORT
            ).show()
        } else {
            AlertDialog.Builder(this)
                .setTitle(R.string.rhvoice_missing_title)
                .setMessage(R.string.rhvoice_missing_message)
                .setPositiveButton(R.string.rhvoice_missing_ok, null)
                .show()
        }
    }

    // Voice data readiness is checked via VoiceDataInstaller (see checkRhvoiceInstalled) -
    // no external package to check anymore, everything is bundled and runs in-process.
}
