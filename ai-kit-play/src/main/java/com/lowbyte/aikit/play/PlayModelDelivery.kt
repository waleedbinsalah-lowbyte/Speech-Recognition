package com.lowbyte.aikit.play

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.google.android.play.core.assetpacks.AssetPackException
import com.google.android.play.core.assetpacks.AssetPackManager
import com.google.android.play.core.assetpacks.AssetPackManagerFactory
import com.google.android.play.core.assetpacks.AssetPackState
import com.google.android.play.core.assetpacks.AssetPackStateUpdateListener
import com.google.android.play.core.assetpacks.model.AssetPackErrorCode
import com.google.android.play.core.assetpacks.model.AssetPackStatus
import com.google.android.play.core.ktx.requestFetch
import com.google.android.play.core.ktx.requestRemovePack
import com.lowbyte.aikit.AiKit
import com.lowbyte.aikit.AiKitException
import com.lowbyte.aikit.ModelDownloadState
import com.lowbyte.aikit.WhisperModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile
import java.io.File

/**
 * Gets Whisper models through Google Play Asset Delivery.
 *
 * The app ships each model as an on-demand asset pack (see the `whisper_base` module of the sample).
 * [ensureInstalled] asks Play for the pack, reports progress, then copies the model into AiKit's
 * folder, checks its SHA-256 and removes the pack so the model is stored only once.
 *
 * Play keeps downloading in the background if the user leaves the screen; collecting again picks
 * the download up where it is. When the app was not installed from Google Play (debug builds,
 * sideloaded APKs), it falls back to [com.lowbyte.aikit.ModelManager.download] over HTTP.
 *
 * @param packNameFor asset pack name for each model. Default: `whisper_base` for [WhisperModel.BASE].
 * @param fallbackToHttp download over HTTP when Play Asset Delivery is not available.
 * @param httpInBackground do that HTTP download with WorkManager
 *   ([com.lowbyte.aikit.ModelManager.downloadInBackground]) so it also survives leaving the app.
 */
public class PlayModelDelivery(
    private val context: Context,
    private val aiKit: AiKit,
    private val packNameFor: (WhisperModel) -> String = { "whisper_" + it.name.lowercase() },
    private val fallbackToHttp: Boolean = true,
    private val httpInBackground: Boolean = true,
    private val manager: AssetPackManager = AssetPackManagerFactory.getInstance(context.applicationContext),
) {

    /**
     * Returns at once with [ModelDownloadState.Installed] if [model] is on the phone, otherwise
     * gets it from Google Play (or over HTTP, see [fallbackToHttp]).
     *
     * Emits [ModelDownloadState.WaitingForConfirmation] when Play needs the user's OK, for example
     * for mobile data; call [showConfirmation] then.
     */
    public fun ensureInstalled(model: WhisperModel = aiKit.config.model): Flow<ModelDownloadState> = flow {
        if (aiKit.models.isInstalled(model)) {
            emit(ModelDownloadState.Installed(aiKit.models.fileFor(model)))
            return@flow
        }
        if (fallbackToHttp && !canUsePlay()) {
            // Run from Android Studio or sideloaded: Play has no asset packs for this install.
            emitAll(httpDownload(model))
            return@flow
        }
        emitAll(
            fromPlay(model).catch { e ->
                val code = playErrorCode(e)
                if (fallbackToHttp && code in NOT_FROM_PLAY) emitAll(httpDownload(model)) else throw mapError(model, e)
            },
        )
    }

    private fun httpDownload(model: WhisperModel): Flow<ModelDownloadState> =
        if (httpInBackground) aiKit.models.downloadInBackground(model) else aiKit.models.download(model)

    /**
     * True when this install can get asset packs: installed by Google Play, or installed with
     * `bundletool install-apks` from a `--local-testing` build.
     */
    public fun canUsePlay(): Boolean {
        val pm = context.packageManager
        val pkg = context.packageName
        val installer = try {
            if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(pkg).installingPackageName
            else @Suppress("DEPRECATION") pm.getInstallerPackageName(pkg)
        } catch (_: Exception) {
            null
        }
        if (installer == PLAY_STORE) return true
        val meta = try {
            pm.getApplicationInfo(pkg, PackageManager.GET_META_DATA).metaData
        } catch (_: Exception) {
            null
        }
        return meta?.containsKey(LOCAL_TESTING_KEY) == true
    }

    /** Shows Play's dialog that lets the user allow the download (for example over mobile data). */
    public fun showConfirmation(activity: Activity) {
        manager.showConfirmationDialog(activity)
    }

    /** Stops Play's download of [model]. Bytes already downloaded by Play may be lost. */
    public fun cancel(model: WhisperModel) {
        manager.cancel(listOf(packNameFor(model)))
    }

    private fun fromPlay(model: WhisperModel): Flow<ModelDownloadState> = flow {
        val pack = packNameFor(model)
        if (manager.getPackLocation(pack) == null) emitAll(fetch(pack))
        val location = manager.getPackLocation(pack)
            ?: throw AiKitException.DownloadFailed(model, "Play finished but asset pack $pack is missing")
        val source = File(location.assetsPath() ?: location.path(), model.fileName)
        if (!source.isFile) throw AiKitException.DownloadFailed(model, "Asset pack $pack has no ${model.fileName}")

        emit(ModelDownloadState.Verifying)
        val installed = aiKit.models.installFromFile(model, source)
        // The model now lives in AiKit's folder, so free Play's copy.
        try {
            manager.requestRemovePack(pack)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
        emit(ModelDownloadState.Installed(installed))
    }

    /** Asks Play for [pack] and emits progress until it is on the phone. */
    private fun fetch(pack: String): Flow<ModelDownloadState> = callbackFlow<AssetPackState> {
        val listener = AssetPackStateUpdateListener { state -> if (state.name() == pack) trySend(state) }
        manager.registerListener(listener)
        try {
            manager.requestFetch(listOf(pack)).packStates()[pack]?.let { trySend(it) }
        } catch (e: Exception) {
            manager.unregisterListener(listener)
            throw e
        }
        awaitClose { manager.unregisterListener(listener) }
    }.transformWhile { state ->
        val total = state.totalBytesToDownload()
        when (state.status()) {
            AssetPackStatus.PENDING -> { emit(ModelDownloadState.Downloading(0, total)); true }
            AssetPackStatus.DOWNLOADING -> { emit(ModelDownloadState.Downloading(state.bytesDownloaded(), total)); true }
            AssetPackStatus.TRANSFERRING -> { emit(ModelDownloadState.Downloading(total, total)); true }
            AssetPackStatus.WAITING_FOR_WIFI,
            AssetPackStatus.REQUIRES_USER_CONFIRMATION -> { emit(ModelDownloadState.WaitingForConfirmation); true }
            AssetPackStatus.COMPLETED -> false
            AssetPackStatus.FAILED -> throw PackFailed(state.errorCode())
            AssetPackStatus.CANCELED -> throw PackFailed(CANCELED)
            else -> true // UNKNOWN, NOT_INSTALLED: wait for the next update
        }
    }

    private class PackFailed(val code: Int) : Exception("Asset pack failed with error $code")

    private fun playErrorCode(e: Throwable): Int? = when (e) {
        is AssetPackException -> e.errorCode
        is PackFailed -> e.code
        else -> null
    }

    private fun mapError(model: WhisperModel, e: Throwable): Throwable = when (val code = playErrorCode(e)) {
        null -> e
        AssetPackErrorCode.INSUFFICIENT_STORAGE ->
            AiKitException.NotEnoughStorage("Not enough storage for ${model.fileName} (Play error $code)")
        CANCELED -> AiKitException.DownloadFailed(model, "Download of ${model.fileName} was cancelled")
        else -> AiKitException.DownloadFailed(model, "Google Play could not deliver ${model.fileName} (error $code)", cause = e)
    }

    private companion object {
        const val CANCELED = Int.MIN_VALUE
        const val PLAY_STORE = "com.android.vending"
        /** Meta-data bundletool adds to the app for `--local-testing` builds. */
        const val LOCAL_TESTING_KEY = "local_testing_dir"

        /** Errors meaning "this install cannot use Play Asset Delivery", so HTTP is the way. */
        val NOT_FROM_PLAY = setOf(
            AssetPackErrorCode.API_NOT_AVAILABLE,
            AssetPackErrorCode.APP_UNAVAILABLE,
            AssetPackErrorCode.PACK_UNAVAILABLE,
            AssetPackErrorCode.APP_NOT_OWNED,
            AssetPackErrorCode.UNRECOGNIZED_INSTALLATION,
            AssetPackErrorCode.INVALID_REQUEST,
        )
    }
}
