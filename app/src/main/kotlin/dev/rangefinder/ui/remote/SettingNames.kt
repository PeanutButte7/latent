package dev.rangefinder.ui.remote

import androidx.annotation.StringRes
import dev.rangefinder.R
import dev.rangefinder.camera.SettingId
import dev.rangefinder.camera.SettingOption

/** The strip, in order, with the caption for each. Quick toggles and the sheet hold the rest. */
internal val STRIP: List<Pair<SettingId, Int>> = listOf(
    SettingId.ShutterSpeed to R.string.remote_caption_shutter_speed,
    SettingId.Aperture to R.string.remote_caption_aperture,
    SettingId.Iso to R.string.remote_caption_iso,
    SettingId.ExposureCompensation to R.string.remote_caption_exposure_compensation,
    SettingId.WhiteBalance to R.string.remote_caption_white_balance,
    SettingId.FilmSimulation to R.string.remote_caption_film_simulation,
)

internal val SHEET: List<SettingId> = listOf(
    SettingId.DriveMode,
    SettingId.DynamicRange,
    SettingId.ImageQuality,
    SettingId.ImageSize,
    SettingId.FocusMode,
    SettingId.ExposureMode,
)

@get:StringRes
internal val SettingId.nameRes: Int
    get() = when (this) {
        SettingId.Iso -> R.string.remote_setting_iso
        SettingId.ShutterSpeed -> R.string.remote_setting_shutter_speed
        SettingId.Aperture -> R.string.remote_setting_aperture
        SettingId.ExposureCompensation -> R.string.remote_setting_exposure_compensation
        SettingId.WhiteBalance -> R.string.remote_setting_white_balance
        SettingId.FilmSimulation -> R.string.remote_setting_film_simulation
        SettingId.FlashMode -> R.string.remote_setting_flash
        SettingId.SelfTimer -> R.string.remote_setting_self_timer
        SettingId.FocusMode -> R.string.remote_setting_focus_mode
        SettingId.ExposureMode -> R.string.remote_setting_exposure_mode
        SettingId.ImageQuality -> R.string.remote_setting_image_quality
        SettingId.ImageSize -> R.string.remote_setting_image_size
        SettingId.DynamicRange -> R.string.remote_setting_dynamic_range
        SettingId.DriveMode -> R.string.remote_setting_drive_mode
    }

/** "Provia / Standard" is "Provia" where space is short. Fractions such as "1/250" stay whole. */
internal val SettingOption.shortLabel: String get() = label.substringBefore(" / ")
