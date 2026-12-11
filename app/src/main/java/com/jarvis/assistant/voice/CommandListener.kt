package com.jarvis.assistant.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.jarvis.assistant.router.AlternativePicker
import com.jarvis.assistant.router.FastCommandRouter
import com.jarvis.assistant.router.MemoryIntentParser
import com.jarvis.assistant.tasks.TaskControl

/** One-shot transcription of what the user says after the wake word. Must be used on the main thread. */
class CommandListener(private val context: Context) {
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val recognizer: SpeechRecognizer? =
        if (SpeechRecognizer.isRecognitionAvailable(context)) SpeechRecognizer.createSpeechRecognizer(context) else null
    private var onResult: ((String?) -> Unit)? = null
    private var language: String? = null
    private var triedClientRetry = false
    private var triedLanguageFallback = false

    fun listen(onResult: (String?) -> Unit) = listen(null, onResult)

    /**
     * [language] is a BCP-47 tag such as "hi-IN". Google's Hindi recognizer also understands Hinglish (English words
     * inside Hindi sentences) and may answer in Devanagari or Roman letters; the command router accepts both.
     */
    fun listen(language: String?, onResult: (String?) -> Unit) {
        cancel()
        val r = recognizer ?: run { onResult(null); return }
        this.onResult = onResult
        this.language = language
        triedClientRetry = false
        triedLanguageFallback = false
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                // Google returns several guesses. Take the first one Jarvis can act on, not just the first one.
                val alternatives = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                deliver(AlternativePicker.pick(alternatives) { text -> isActionable(text) })
            }
            override fun onError(error: Int) {
                if (error == SpeechRecognizer.ERROR_CLIENT && !triedClientRetry) {
                    triedClientRetry = true
                    r.cancel()
                    handler.postDelayed({ if (isCurrent(r)) r.startListening(buildIntent(language)) }, 350)
                    return
                }
                if (error in intArrayOf(12, 13) && language != null && !triedLanguageFallback) {
                    triedLanguageFallback = true
                    r.cancel()
                    handler.postDelayed({ if (isCurrent(r)) r.startListening(buildIntent(null)) }, 350)
                    return
                }
                deliver(null)
            }
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        r.startListening(buildIntent(language))
    }

    fun cancel() {
        onResult = null
        handler.removeCallbacksAndMessages(null)
        recognizer?.cancel()
    }

    fun destroy() {
        cancel()
        recognizer?.destroy()
    }

    private fun deliver(text: String?) {
        val callback = onResult ?: return
        onResult = null
        callback(text)
    }

    private fun isCurrent(r: SpeechRecognizer) = recognizer === r && onResult != null

    private fun isActionable(text: String) =
        FastCommandRouter.parse(text) != null ||
            MemoryIntentParser.parse(text) != null ||
            TaskControl.parse(text) != null

    private fun buildIntent(language: String?) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
        .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L)
        .also { intent ->
            if (language != null) intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language)
        }
}
