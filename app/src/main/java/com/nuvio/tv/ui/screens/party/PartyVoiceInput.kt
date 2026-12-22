package com.nuvio.tv.ui.screens.party

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.content.ContextCompat
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.nuvio.tv.R
import com.nuvio.tv.core.util.AppLanguage
import java.util.Locale

fun isVoiceInputAvailable(context: Context): Boolean {
    val recognitionAvailable = runCatching {
        SpeechRecognizer.isRecognitionAvailable(context)
    }.getOrDefault(false)
    if (recognitionAvailable) return true
    return runCatching {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        context.packageManager.queryIntentActivities(intent, 0).isNotEmpty()
    }.getOrDefault(false)
}

internal fun partyVoiceLanguageTag(appTag: String, deviceTag: String): String =
    when {
        appTag.startsWith("es-419", ignoreCase = true) -> "es-419"
        deviceTag.isNotBlank() -> deviceTag
        else -> "es-419"
    }

/**
 * Starts voice dictation for a party message.
 *
 * The app listens itself with [SpeechRecognizer] (like the in-app search), so the remote mic is
 * used without leaving the player. The old RecognizerIntent path is only a fallback: on many
 * Google TV sets that intent opens Google Assistant, which treats speech or typing as its own
 * search and returns nothing to the app.
 */
@Composable
fun rememberPartyVoiceLauncher(
    onResult: (String) -> Unit,
    onNoSpeech: () -> Unit = {},
    onUnavailable: () -> Unit = {},
    onListeningChanged: (Boolean) -> Unit = {},
): () -> Unit {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val latestOnResult by rememberUpdatedState(onResult)
    val latestOnNoSpeech by rememberUpdatedState(onNoSpeech)
    val latestOnUnavailable by rememberUpdatedState(onUnavailable)
    val latestOnListeningChanged by rememberUpdatedState(onListeningChanged)

    val language = partyVoiceLanguageTag(
        appTag = AppLanguage.effectiveTag(configuration),
        deviceTag = Locale.getDefault().toLanguageTag(),
    )

    fun buildIntent(forActivity: Boolean) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        if (forActivity) {
            putExtra(RecognizerIntent.EXTRA_PROMPT, context.getString(R.string.party_voice_prompt))
            // Prefer Google's transcription activity, which returns the text, over Assistant.
            val tts = "com.google.android.tts"
            val resolvesToTts = runCatching {
                context.packageManager.queryIntentActivities(Intent(this).setPackage(tts), 0).isNotEmpty()
            }.getOrDefault(false)
            if (resolvesToTts) setPackage(tts)
        }
    }

    val activityLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { activityResult ->
        latestOnListeningChanged(false)
        if (activityResult.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val spoken = activityResult.data
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
            ?.trim()
        if (!spoken.isNullOrBlank()) latestOnResult(spoken) else latestOnNoSpeech()
    }

    fun launchActivityFallback() {
        val hasActivity = runCatching {
            context.packageManager.queryIntentActivities(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), 0
            ).isNotEmpty()
        }.getOrDefault(false)
        if (!hasActivity) {
            latestOnListeningChanged(false)
            latestOnUnavailable()
            return
        }
        latestOnListeningChanged(true)
        try {
            activityLauncher.launch(buildIntent(forActivity = true))
        } catch (_: ActivityNotFoundException) {
            latestOnListeningChanged(false)
            latestOnUnavailable()
        } catch (_: Throwable) {
            latestOnListeningChanged(false)
            latestOnUnavailable()
        }
    }

    val recognitionAvailable = remember(context) {
        runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)
    }
    val speechRecognizer = remember(context, recognitionAvailable) {
        if (!recognitionAvailable) null
        else runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
    }

    DisposableEffect(speechRecognizer) {
        val listener = object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            override fun onError(error: Int) {
                latestOnListeningChanged(false)
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> latestOnNoSpeech()
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> Unit
                    // Recognizer service broken or refused: try the system dictation screen.
                    else -> launchActivityFallback()
                }
            }

            override fun onResults(results: Bundle?) {
                latestOnListeningChanged(false)
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                if (!spoken.isNullOrBlank()) latestOnResult(spoken) else latestOnNoSpeech()
            }
        }
        speechRecognizer?.setRecognitionListener(listener)
        onDispose {
            latestOnListeningChanged(false)
            speechRecognizer?.setRecognitionListener(null)
            runCatching { speechRecognizer?.destroy() }
        }
    }

    fun startInApp() {
        val recognizer = speechRecognizer ?: return launchActivityFallback()
        latestOnListeningChanged(true)
        runCatching {
            recognizer.cancel()
            recognizer.startListening(buildIntent(forActivity = false))
        }.onFailure { launchActivityFallback() }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        latestOnListeningChanged(false)
        if (granted) startInApp() else launchActivityFallback()
    }

    return remember(context, speechRecognizer, activityLauncher, permissionLauncher) {
        {
            if (speechRecognizer == null) {
                launchActivityFallback()
            } else if (
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                startInApp()
            } else {
                // Keeps the player from pausing behind the permission dialog.
                latestOnListeningChanged(true)
                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }
}
