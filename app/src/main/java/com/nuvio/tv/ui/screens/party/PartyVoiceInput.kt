package com.nuvio.tv.ui.screens.party

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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

    DisposableEffect(Unit) {
        onDispose {
            latestOnListeningChanged(false)
        }
    }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { activityResult ->
        latestOnListeningChanged(false)
        if (activityResult.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val spoken = activityResult.data
            ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            ?.firstOrNull()
            ?.trim()
        if (!spoken.isNullOrBlank()) {
            latestOnResult(spoken)
        } else {
            latestOnNoSpeech()
        }
    }

    return remember(context, configuration, launcher) {
        {
            if (!isVoiceInputAvailable(context)) {
                latestOnUnavailable()
            } else {
                val language = partyVoiceLanguageTag(
                    appTag = AppLanguage.effectiveTag(configuration),
                    deviceTag = Locale.getDefault().toLanguageTag(),
                )
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                    putExtra(RecognizerIntent.EXTRA_PROMPT, context.getString(R.string.party_voice_prompt))
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                latestOnListeningChanged(true)
                try {
                    launcher.launch(intent)
                } catch (_: ActivityNotFoundException) {
                    latestOnListeningChanged(false)
                    latestOnUnavailable()
                } catch (_: Throwable) {
                    latestOnListeningChanged(false)
                    latestOnUnavailable()
                }
            }
        }
    }
}
