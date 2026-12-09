package com.lowbyte.aikit.translate

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.lowbyte.aikit.AiKit
import com.lowbyte.aikit.AiKitException
import com.lowbyte.aikit.Language
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Translates caption text on the phone (see [AiKitTranslator]). */
public val AiKit.translator: AiKitTranslator get() = AiKitTranslator.shared

/** Emitted by [AiKitTranslator.downloadLanguage]. ML Kit reports no byte progress. */
public sealed interface TranslateDownloadState {
    /** The language models are downloading (or waiting for Wi-Fi when asked for Wi-Fi only). */
    public data object Downloading : TranslateDownloadState

    /** Both languages are on the phone. Always the last value on success. */
    public data object Ready : TranslateDownloadState

    /** The download failed; [error] is an [AiKitException]. Always the last value on failure. */
    public data class Failed(val error: AiKitException) : TranslateDownloadState
}

/**
 * On-device translation with Google ML Kit, for captions. Each language needs a model of about
 * 30 MB, downloaded once with [downloadLanguage]; after that translation works offline.
 * English is always on the phone.
 *
 * ```
 * val t = aiKit.translator
 * if (!t.isLanguageReady(from, to)) t.downloadLanguage(from, to, wifiOnly = true).collect { ... }
 * val spanish = t.translate(lines, from, to)
 * ```
 *
 * [Language.AUTO] is not a translation language: pass the language the captions were heard in.
 */
public class AiKitTranslator internal constructor() {

    /** True when ML Kit can translate from or to [language]. */
    public fun supports(language: Language): Boolean = mlKitCode(language) != null

    /** True when the models for both languages are on the phone. */
    public suspend fun isLanguageReady(from: Language, to: Language): Boolean {
        val codes = listOf(codeOf(from), codeOf(to)).filter { it != TranslateLanguage.ENGLISH }
        if (codes.isEmpty()) return true
        val downloaded = try {
            RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw AiKitException.TranslationFailed("Could not list translation models: ${e.message}", e)
        }.map { it.language }.toSet()
        return codes.all { it in downloaded }
    }

    /**
     * Downloads the models for [from] and [to] if they are not on the phone. With [wifiOnly] the
     * download waits for Wi-Fi. Ends with [TranslateDownloadState.Ready] or
     * [TranslateDownloadState.Failed]. Cancelling the flow stops waiting (ML Kit may finish the
     * download in the background).
     */
    public fun downloadLanguage(from: Language, to: Language, wifiOnly: Boolean): Flow<TranslateDownloadState> = flow {
        val translator = try {
            client(from, to)
        } catch (e: AiKitException) {
            emit(TranslateDownloadState.Failed(e))
            return@flow
        }
        try {
            emit(TranslateDownloadState.Downloading)
            val conditions = DownloadConditions.Builder().apply { if (wifiOnly) requireWifi() }.build()
            translator.downloadModelIfNeeded(conditions).await()
            emit(TranslateDownloadState.Ready)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emit(
                TranslateDownloadState.Failed(
                    AiKitException.TranslationFailed("The translation model could not be downloaded: ${e.message}", e),
                ),
            )
        } finally {
            translator.close()
        }
    }

    /**
     * Translates [lines] from [from] to [to], one result per line in the same order (blank lines
     * stay blank). Throws [AiKitException.TranslationModelMissing] when the models are not
     * downloaded, [AiKitException.TranslationLanguageUnsupported] and
     * [AiKitException.TranslationFailed].
     */
    public suspend fun translate(lines: List<String>, from: Language, to: Language): List<String> {
        if (lines.isEmpty() || codeOf(from) == codeOf(to)) return lines.toList()
        if (!isLanguageReady(from, to)) throw AiKitException.TranslationModelMissing(from, to)
        val translator = client(from, to)
        try {
            return lines.map { line ->
                if (line.isBlank()) line else translator.translate(line).await()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw AiKitException.TranslationFailed("Translation failed: ${e.message}", e)
        } finally {
            translator.close()
        }
    }

    private fun client(from: Language, to: Language): Translator = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(codeOf(from))
            .setTargetLanguage(codeOf(to))
            .build(),
    )

    private fun codeOf(language: Language): String =
        mlKitCode(language) ?: throw AiKitException.TranslationLanguageUnsupported(language)

    internal companion object {
        val shared: AiKitTranslator by lazy { AiKitTranslator() }

        /** AiKit (Whisper) language code to ML Kit's, or null when ML Kit can't translate it. */
        fun mlKitCode(language: Language): String? {
            if (language == Language.AUTO) return null
            return TranslateLanguage.fromLanguageTag(language.code)
        }
    }
}

/** Waits for a Play services [Task] without the extra coroutines-play-services library. */
private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnCompleteListener { task ->
        val error = task.exception
        when {
            task.isCanceled -> cont.cancel()
            error != null -> cont.resumeWithException(error)
            else -> cont.resume(task.result)
        }
    }
}
