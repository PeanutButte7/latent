package dev.rangefinder.ui.remote

import dev.rangefinder.camera.RemoteSetting
import dev.rangefinder.camera.SettingId
import dev.rangefinder.camera.SettingOption

/*
 * The camera's settings as text, to lay out the screen with them before the camera has told the new
 * ones. One line each: id, whether the app may change it, raw value, label. The choices are left out,
 * since nothing can be chosen until the camera is there.
 */

internal fun encodeSettings(settings: Map<SettingId, RemoteSetting>): String =
    settings.values.joinToString("\n") { setting ->
        val value = setting.current
        listOf(setting.id.name, setting.options.isNotEmpty(), value?.raw ?: "", value?.label ?: "").joinToString("\t")
    }

/** Skips what it cannot read, such as settings that no longer exist. */
internal fun decodeSettings(text: String): Map<SettingId, RemoteSetting> = text.lines().mapNotNull { line ->
    val parts = line.split('\t', limit = 4)
    val id = SettingId.entries.find { it.name == parts[0] }
    if (id == null || parts.size < 4) return@mapNotNull null
    val value = parts[2].toLongOrNull()?.let { SettingOption(it, parts[3]) }
    // One option is enough to say that it is not locked.
    val options = if (parts[1].toBoolean()) listOf(value ?: SettingOption(0, "")) else emptyList()
    id to RemoteSetting(id, value, options)
}.toMap()
