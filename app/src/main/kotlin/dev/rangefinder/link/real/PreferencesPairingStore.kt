package dev.rangefinder.link.real

import android.content.Context
import androidx.core.content.edit
import java.security.SecureRandom

/** SharedPreferences rather than DataStore, because the app needs the pairing on its first frame. */
internal class PreferencesPairingStore(context: Context) : PairingStore {
    private val preferences = context.getSharedPreferences("camera_link", Context.MODE_PRIVATE)

    override fun load(): PairingRecord? {
        return PairingRecord(
            address = preferences.getString(ADDRESS, null) ?: return null,
            name = preferences.getString(NAME, null) ?: return null,
            model = preferences.getString(MODEL, null),
            token = preferences.getString(TOKEN, null)?.let(Bytes::fromHex),
            serial = preferences.getString(SERIAL, null)?.let(Bytes::fromHex),
            accessPoint = preferences.getString(SSID, null)
                ?.let { AccessPoint(it, preferences.getString(WIFI_PASSWORD, null)) },
        )
    }

    /** A null value removes its key, so a null [record] removes them all. */
    override fun save(record: PairingRecord?) = preferences.edit {
        putString(ADDRESS, record?.address)
        putString(NAME, record?.name)
        putString(MODEL, record?.model)
        putString(TOKEN, record?.token?.hex)
        putString(SERIAL, record?.serial?.hex)
        putString(SSID, record?.accessPoint?.ssid)
        putString(WIFI_PASSWORD, record?.accessPoint?.password)
    }

    override fun clientGuid(): ByteArray {
        preferences.getString(GUID, null)?.let { return Bytes.fromHex(it).array }
        val guid = ByteArray(16).also(SecureRandom()::nextBytes)
        preferences.edit { putString(GUID, guid.toHex()) }
        return guid
    }

    private companion object {
        const val ADDRESS = "address"
        const val NAME = "name"
        const val MODEL = "model"
        const val TOKEN = "token"
        const val SERIAL = "serial"
        const val SSID = "ssid"
        const val WIFI_PASSWORD = "wifi_password"
        const val GUID = "client_guid"
    }
}
