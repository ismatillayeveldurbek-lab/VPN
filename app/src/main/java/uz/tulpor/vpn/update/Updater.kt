package uz.tulpor.vpn.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import uz.tulpor.vpn.BuildConfig
import uz.tulpor.vpn.data.AccountApi
import uz.tulpor.vpn.data.Release
import java.io.File

/** Where an in-app update stands. */
sealed interface UpdateState {
    data object None : UpdateState
    data class Available(val release: Release) : UpdateState
    data class Downloading(val release: Release, val progress: Float) : UpdateState
    data class Ready(val release: Release, val file: File) : UpdateState
    data class Failed(val release: Release, val reason: Reason) : UpdateState

    enum class Reason { NETWORK, CHECKSUM }
}

val UpdateState.release: Release?
    get() = when (this) {
        UpdateState.None -> null
        is UpdateState.Available -> release
        is UpdateState.Downloading -> release
        is UpdateState.Ready -> release
        is UpdateState.Failed -> release
    }

/**
 * In-app updates: the admin uploads a new APK to the backend; the app compares its
 * version code, downloads the file over the pinned connection, checks its SHA-256 and
 * hands it to the system installer (the user confirms the install there).
 */
class Updater(private val context: Context, private val api: AccountApi) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.None)
    val state: StateFlow<UpdateState> = _state

    /** Version code the user chose "later" for; asked again on the next app start. */
    private var dismissed = -1

    private val dir get() = File(context.cacheDir, "updates")

    /** Returns true when a newer version exists. */
    suspend fun check(): Boolean {
        val r = runCatching { api.latestRelease() }.getOrNull()
        if (r == null || r.versionCode <= BuildConfig.VERSION_CODE) {
            if (_state.value !is UpdateState.Downloading) _state.value = UpdateState.None
            dir.deleteRecursively()
            return false
        }
        val cur = _state.value
        val sameVersion = cur.release?.versionCode == r.versionCode && cur.release?.sha256 == r.sha256
        if (cur is UpdateState.Downloading && sameVersion) return true
        if (cur is UpdateState.Ready && sameVersion && cur.file.exists()) {
            _state.value = cur.copy(release = r); return true
        }
        if (!r.required && dismissed == r.versionCode) return true
        _state.value = UpdateState.Available(r)
        return true
    }

    fun dismiss() {
        val r = _state.value.release ?: return
        if (r.required) return
        dismissed = r.versionCode
        _state.value = UpdateState.None
    }

    suspend fun download() {
        val r = _state.value.release ?: return
        if (_state.value is UpdateState.Downloading) return
        _state.value = UpdateState.Downloading(r, 0f)
        dir.deleteRecursively(); dir.mkdirs()
        val file = File(dir, "tulpor-${r.versionCode}.apk")
        val hash = runCatching { api.downloadRelease(file) { p -> _state.value = UpdateState.Downloading(r, p) } }
            .getOrElse {
                file.delete()
                _state.value = UpdateState.Failed(r, UpdateState.Reason.NETWORK)
                return
            }
        if (r.sha256.isNotBlank() && !hash.equals(r.sha256, ignoreCase = true)) {
            file.delete()
            _state.value = UpdateState.Failed(r, UpdateState.Reason.CHECKSUM)
            return
        }
        _state.value = UpdateState.Ready(r, file)
    }

    /** True when Android lets us open the installer (Android 8+ asks once per app). */
    fun canInstall(): Boolean = Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    /** Opens the screen where the user allows installs from Tulpor. */
    fun allowInstallIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName))

    fun installIntent(file: File): Intent {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
