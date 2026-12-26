package dev.rangefinder.settings

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.rangefinder.camera.CameraOrientation
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private val Context.dataStore by preferencesDataStore(
    name = "settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** How the camera is held, as far as the live view is concerned. */
enum class LiveViewTurn {
    /** As the camera says, all the time or with each photo; until then as it was last time. */
    Auto,
    Landscape,

    /** Portrait, with the camera's shutter button at the top. */
    TurnedLeft,

    /** Portrait, with the camera's shutter button at the bottom. */
    TurnedRight,
}

/** User preferences. Storing one does not apply it; its owner collects the flow. */
class AppSettings(context: Context) {
    private val store = context.applicationContext.dataStore

    val gridColumns: Flow<Int> = read(GRID_COLUMNS, 3)
    suspend fun setGridColumns(columns: Int) {
        require(columns in 1..3) { "Grid has 1 to 3 columns, not $columns" }
        write(GRID_COLUMNS, columns)
    }

    val geotagging: Flow<Boolean> = read(GEOTAGGING, false)
    suspend fun setGeotagging(enabled: Boolean) = write(GEOTAGGING, enabled)

    /** Whether the notification of the service behind [geotagging] is one to be seen. */
    val geotagNotification: Flow<Boolean> = read(GEOTAG_NOTIFICATION, true)
    suspend fun setGeotagNotification(shown: Boolean) = write(GEOTAG_NOTIFICATION, shown)

    /** Raise the alarm when [geotagging] should be working and is not. */
    val geotagWarning: Flow<Boolean> = read(GEOTAG_WARNING, false)
    suspend fun setGeotagWarning(enabled: Boolean) = write(GEOTAG_WARNING, enabled)

    val autoImport: Flow<Boolean> = read(AUTO_IMPORT, false)
    suspend fun setAutoImport(enabled: Boolean) = write(AUTO_IMPORT, enabled)

    val gridOverlay: Flow<Boolean> = read(GRID_OVERLAY, false)
    suspend fun setGridOverlay(enabled: Boolean) = write(GRID_OVERLAY, enabled)

    val volumeKeyShutter: Flow<Boolean> = read(VOLUME_KEY_SHUTTER, true)
    suspend fun setVolumeKeyShutter(enabled: Boolean) = write(VOLUME_KEY_SHUTTER, enabled)

    val cameraLook: Flow<CameraLook> =
        store.data.map { CameraLook(hood = lensHood(it[LENS_HOOD], it[SQUARE_HOOD])) }.distinctUntilChanged()
    suspend fun setLensHood(hood: LensHood) = write(LENS_HOOD, hood.name)

    /** Connect the camera's Wi-Fi whenever the app is open, and let go of it some time after. */
    val autoConnectWifi: Flow<Boolean> = read(AUTO_CONNECT_WIFI, true)
    suspend fun setAutoConnectWifi(enabled: Boolean) = write(AUTO_CONNECT_WIFI, enabled)

    /** How Remote shows the camera's picture. */
    val liveViewTurn: Flow<LiveViewTurn> = read(LIVE_VIEW_TURN, "").map { name ->
        LiveViewTurn.entries.find { it.name == name } ?: LiveViewTurn.Auto
    }
    suspend fun setLiveViewTurn(turn: LiveViewTurn) = write(LIVE_VIEW_TURN, turn.name)

    /** Whether Remote's picture fills the screen, cropped, rather than being shown whole. */
    val liveViewFill: Flow<Boolean> = read(LIVE_VIEW_FILL, true)
    suspend fun setLiveViewFill(fill: Boolean) = write(LIVE_VIEW_FILL, fill)

    /** How the camera was held when that was last known; null before the first time. */
    val cameraHeld: Flow<CameraOrientation?> = read(CAMERA_HELD, "").map { name ->
        CameraOrientation.entries.find { it.name == name }
    }
    suspend fun setCameraHeld(orientation: CameraOrientation) = write(CAMERA_HELD, orientation.name)

    /** The camera's settings when Remote last saw them, in a form of its own; empty before the first time. */
    val remoteSettings: Flow<String> = read(REMOTE_SETTINGS, "")
    suspend fun setRemoteSettings(settings: String) = write(REMOTE_SETTINGS, settings)

    /**
     * Read once, when the process starts. A file of its own, which is there or not: the first frame
     * depends on it, and opening the other preferences takes longer than a frame.
     */
    val demoMode: StateFlow<Boolean> get() = _demoMode
    private val demoFile = File(context.filesDir, "demo-mode")
    private val _demoMode = MutableStateFlow(demoFile.exists())
    suspend fun setDemoMode(enabled: Boolean) = withContext(Dispatchers.IO) {
        if (enabled) demoFile.createNewFile() else demoFile.delete()
        _demoMode.value = demoFile.exists()
    }

    private fun <T> read(key: Preferences.Key<T>, default: T): Flow<T> =
        store.data.map { it[key] ?: default }.distinctUntilChanged()

    private suspend fun <T> write(key: Preferences.Key<T>, value: T) {
        store.edit { it[key] = value }
    }

    private companion object {
        val GRID_COLUMNS = intPreferencesKey("grid_columns")
        val GEOTAGGING = booleanPreferencesKey("geotagging")
        val GEOTAG_NOTIFICATION = booleanPreferencesKey("geotag_notification")
        val GEOTAG_WARNING = booleanPreferencesKey("geotag_warning")
        val AUTO_IMPORT = booleanPreferencesKey("auto_import")
        val GRID_OVERLAY = booleanPreferencesKey("grid_overlay")
        val VOLUME_KEY_SHUTTER = booleanPreferencesKey("volume_key_shutter")
        val LENS_HOOD = stringPreferencesKey("lens_hood")

        /** From when there was only one hood. Only read. */
        val SQUARE_HOOD = booleanPreferencesKey("square_hood")
        val AUTO_CONNECT_WIFI = booleanPreferencesKey("auto_connect_wifi")
        val LIVE_VIEW_TURN = stringPreferencesKey("live_view_turn")
        val LIVE_VIEW_FILL = booleanPreferencesKey("live_view_fill")
        val CAMERA_HELD = stringPreferencesKey("camera_held")
        val REMOTE_SETTINGS = stringPreferencesKey("remote_settings")
    }
}

/** @param square what an earlier version stored, which counts until there is a [stored] choice. */
internal fun lensHood(stored: String?, square: Boolean?): LensHood =
    LensHood.entries.find { it.name == stored } ?: if (square == true) LensHood.Slotted else LensHood.None
