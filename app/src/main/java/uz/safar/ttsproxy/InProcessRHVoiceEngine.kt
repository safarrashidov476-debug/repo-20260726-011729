package uz.safar.ttsproxy

import android.speech.tts.SynthesisCallback
import android.speech.tts.TextToSpeech
import android.util.Log
import com.github.olga_yakovleva.rhvoice.SynthesisParameters
import com.github.olga_yakovleva.rhvoice.TTSClient
import com.github.olga_yakovleva.rhvoice.TTSEngine
import com.github.olga_yakovleva.rhvoice.VoiceInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Talks to RHVoice's JNI synthesis engine directly, in this app's own process,
 * instead of binding to a separately-installed RHVoice app over Android's
 * cross-process TextToSpeech/AIDL protocol.
 *
 * Wired into [PhoneGroupingTtsService], which owns the lifecycle: it extracts
 * the bundled voice data via [VoiceDataInstaller] before constructing this
 * class, and calls [shutdown] in its own onDestroy.
 *
 * Voice data: bundled into app assets at build time (see the "Download voice
 * data" CI step) and copied to internal storage by [VoiceDataInstaller] on
 * first run, rather than downloaded on demand like the standalone RHVoice
 * app does - this app is meant to work fully offline.
 */
class InProcessRHVoiceEngine(
    private val configDirPath: String,
    private val voiceDataPaths: List<String>,
    private val packageClientPath: String,
) {
    companion object {
        private const val TAG = "InProcessRHVoice"
        // matches RHVoiceService.Player.setSampleRate(24000) - exposed so callers
        // can call SynthesisCallback.start() themselves exactly once per
        // utterance, since a fresh CallbackForwardingClient is created per
        // speak() call (one per text chunk) and must NOT re-call start().
        const val SAMPLE_RATE = 24000
    }

    private var engine: TTSEngine? = null

    @Synchronized
    fun ensureInitialized(): Boolean {
        if (engine != null) return true
        return try {
            // Constructor signature confirmed correct by a successful CI compile
            // against the real TTSEngine.java from the RHVoice submodule.
            engine = TTSEngine("", configDirPath, voiceDataPaths, packageClientPath, null)
            true
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to construct in-process TTSEngine", e)
            engine = null
            false
        }
    }

    fun getVoices(): List<VoiceInfo> = engine?.voices ?: emptyList()

    fun configure(nativeKey: String, nativeValue: String) {
        engine?.configure(nativeKey, nativeValue)
    }

    fun shutdown() {
        engine?.shutdown()
        engine = null
    }

    /**
     * Synthesizes [text] and streams PCM audio straight into [callback] as
     * RHVoice produces it - no temp file, no waiting for the whole utterance,
     * no cross-process hop. Mirrors RHVoiceService.Player, adapted to write
     * into our own service's SynthesisCallback instead of RHVoice's.
     */
    fun speak(text: String, voiceProfile: String, rate: Double, pitch: Double, callback: SynthesisCallback): Boolean {
        val eng = engine ?: return false
        val params = SynthesisParameters().apply {
            setVoiceProfile(voiceProfile)
            setRate(rate)
            setPitch(pitch)
        }
        val client = CallbackForwardingClient(callback)
        return try {
            eng.speak(text, params, client)
            true
        } catch (e: Throwable) {
            Log.e(TAG, "In-process synthesis failed", e)
            false
        }
    }

    /** Forwards RHVoice's native PCM callbacks directly into an Android SynthesisCallback. */
    private class CallbackForwardingClient(private val callback: SynthesisCallback) : TTSClient {
        private var sampleRate = 0
        private var framesServed = 0
        @Volatile private var cancelled = false

        override fun setSampleRate(sr: Int): Boolean {
            sampleRate = sr
            return true
        }

        override fun playSpeech(samples: ShortArray): Boolean {
            if (cancelled) return false
            val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            buffer.asShortBuffer().put(samples)
            val bytes = buffer.array()
            val maxChunk = callback.maxBufferSize
            var offset = 0
            while (offset < bytes.size) {
                if (cancelled) return false
                val count = minOf(maxChunk, bytes.size - offset)
                if (callback.audioAvailable(bytes, offset, count) != TextToSpeech.SUCCESS) {
                    return false
                }
                offset += count
                framesServed += count / 2
            }
            return true
        }

        override fun rangeStart(start: Int, end: Int): Boolean {
            // Word-boundary callback (API 26+). Safe to skip if not needed.
            return !cancelled
        }

        fun cancel() {
            cancelled = true
        }
    }
}
