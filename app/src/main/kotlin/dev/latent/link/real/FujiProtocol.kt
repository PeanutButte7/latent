// Protocol knowledge ported from libfuji/Fudge (https://github.com/petabyt/libfuji, bluetooth.c)
// and furble (https://github.com/gkoh/furble, Fujifilm*.cpp).
package dev.latent.link.real

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime
import java.util.UUID
import kotlin.math.roundToInt

/** One characteristic of the camera, with the name used in the diagnostics log. */
internal class GattRef(service: String, characteristic: String, val label: String) {
    val service: UUID = UUID.fromString(service)
    val characteristic: UUID = UUID.fromString(characteristic)

    override fun toString() = "$label $characteristic"
}

/** GATT layout and advertisement ids of Fujifilm cameras. */
internal object Fuji {
    const val COMPANY_ID = 0x04d8

    // Advertised services
    val ADV_LEGACY_CAMERA_REMOTE: UUID = UUID.fromString("af854c2e-b214-458e-97e2-912c4ecf2cb8")
    val ADV_LEGACY_XAPP: UUID = UUID.fromString("117c4142-edd4-4c77-8696-dd18eebb770a")

    /** Secure camera waiting for a new phone. */
    val ADV_SECURE_PAIRING: UUID = UUID.fromString("a9d2b304-e8d6-4902-8336-352b772d7597")

    /** Secure camera that is on and looking for a phone it already knows. */
    val ADV_SECURE_PAIRED: UUID = UUID.fromString("123d8f06-62a1-4935-9322-833c531ee225")

    val advertisedServices =
        listOf(ADV_LEGACY_CAMERA_REMOTE, ADV_LEGACY_XAPP, ADV_SECURE_PAIRING, ADV_SECURE_PAIRED)

    private const val LEGACY_PAIR = "91f1de68-dff6-466e-8b65-ff13b0f16fb8"
    private const val SECURE_PAIR = "123d8f06-62a1-4935-9322-833c531ee225"
    private const val CONFIG = "4c0020fe-f3b6-40de-acc9-77d129067b14"
    private const val STATUS = "4e941240-d01d-46b9-a5ea-67636806830b"
    private const val CONTROL = "6514eb81-4e8f-458d-aa2a-e691336cdfac"
    private const val IDENTIFIER = "85b9163e-62d1-49ff-a6f5-054b4630d4a1"

    val legacyToken = GattRef(LEGACY_PAIR, "aba356eb-9633-4e60-b73f-f52516dbd671", "pair-token")
    val legacyIdentifier = GattRef(LEGACY_PAIR, IDENTIFIER, "phone-name")
    val secureStatus = GattRef(SECURE_PAIR, "f557d96b-8284-4667-8793-b971c1deca2a", "pair-status")
    val secureIdentifier = GattRef(SECURE_PAIR, IDENTIFIER, "phone-name")

    /** Indicates 2 while the Wi-Fi service starts, 1 once the access point is up, 0 when idle. */
    val wifiStatus = GattRef(CONFIG, "a68e3f66-0fcc-4395-8d4c-aa980b5877fa", "wifi-status")
    private val indication2 = GattRef(CONFIG, "bd17ba04-b76b-4892-a545-b73ba1f74dae", "ind2")
    private val indication3 = GattRef(CONFIG, "049ec406-ef75-4205-a390-08fe209c51f0", "ind3")

    /** The camera notifies this when it wants the time written to [time]. */
    val timeRequest = GattRef(CONFIG, "f9150137-5d40-4801-a8dc-f7fc5b01da50", "time-request")
    val geotagRequest = GattRef(CONFIG, "ad06c7b7-f41a-46f4-a29a-712055319122", "geotag-request")
    private val notification6 = GattRef(CONFIG, "e6692c5c-b7cd-44f4-95fc-eda07ce32560", "not6")

    val time = GattRef(
        "e872b11f-d526-4ae1-9bb4-89a99d48fa59",
        "b9bfd37f-ccad-4d36-a1ee-018e792b3edf",
        "time",
    )
    val geotag = GattRef(
        "3b46ec2b-48ba-41fd-b1b8-ed860b60d22b",
        "0f36ec14-29e5-411a-a1b6-64ee8383f090",
        "geotag",
    )

    val ssid = GattRef(STATUS, "bf6dc9cf-3606-4ec9-a4c8-d77576e93ea4", "ssid")
    val password = GattRef(STATUS, "e809256a-915c-4967-92e8-53b7d4cad213", "wifi-password")

    /** Reads 1 when the camera is free to start Wi-Fi. */
    val wifiAllowed = GattRef(STATUS, "82a9f452-c5ce-4ef5-8203-3fc9a47f8171", "wifi-allowed")
    val geotagInterval = GattRef(STATUS, "c95d91ae-b247-4d6d-8661-7dd5d6a0f85b", "geotag-interval")

    val shutter = GattRef(CONTROL, "7fcf49c6-4ff0-4777-a03d-1a79166af7a8", "shutter")
    val wifiTrigger = GattRef(CONTROL, "600655e6-3637-42f1-8fb2-44efc5c63b13", "wifi-trigger")

    // Bluetooth SIG standard characteristics; used only when the camera exposes them.
    val deviceName = GattRef(sig(0x1800), sig(0x2a00), "device-name")
    val modelNumber = GattRef(sig(0x180a), sig(0x2a24), "model")
    val firmware = GattRef(sig(0x180a), sig(0x2a26), "firmware")
    val battery = GattRef(sig(0x180f), sig(0x2a19), "battery")

    class Subscription(val ref: GattRef, val indicate: Boolean = false)

    val legacySubscriptions = listOf(
        Subscription(ssid),
        Subscription(wifiStatus, indicate = true),
        Subscription(indication2, indicate = true),
        Subscription(timeRequest),
        Subscription(geotagRequest),
        Subscription(indication3, indicate = true),
    )

    val secureSubscriptions = listOf(
        Subscription(wifiStatus, indicate = true),
        Subscription(indication2, indicate = true),
        Subscription(timeRequest),
        Subscription(geotagRequest),
        Subscription(
            GattRef(
                "804daa8e-ffeb-4ab3-8e75-6edd7303208d",
                "7170fd5a-56d9-4c19-b043-7a7047d8e1a0",
                "not3",
            ),
        ),
        Subscription(ssid),
        Subscription(GattRef(STATUS, "75823784-fbb7-4b71-abae-cd9a34072e3c", "not5")),
        Subscription(notification6),
        Subscription(GattRef(STATUS, "aab609c4-94dd-4d89-bc60-665d5090b828", "not7")),
        Subscription(GattRef(STATUS, "2a125640-706d-4dd1-b420-c0f4ab93c361", "not8")),
        Subscription(wifiAllowed),
        Subscription(GattRef(STATUS, "deef7187-3f43-4364-9e22-11a8c8a15951", "not10")),
        Subscription(geotagInterval),
    )

    private fun sig(id: Int) = "%08x-0000-1000-8000-00805f9b34fb".format(id)
}

/** What a Fujifilm camera's advertisement says about it. */
internal data class FujiAdvertisement(
    val inPairingMode: Boolean,
    val secure: Boolean,
    /** Legacy pairing secret; written back to the camera on every connection. */
    val token: Bytes? = null,
    /** Identifies a secure camera in its later advertisements. */
    val serial: Bytes? = null,
) {
    companion object {
        private const val TYPE_TOKEN: Byte = 0x02
        private const val TOKEN_LENGTH = 4
        private const val SERIAL_LENGTH = 5

        /**
         * @param manufacturerData payload under [Fuji.COMPANY_ID], without the company id itself.
         * @return null when this is not a Fujifilm camera.
         */
        fun parse(manufacturerData: ByteArray?, services: Collection<UUID>): FujiAdvertisement? {
            if (manufacturerData == null && services.none { it in Fuji.advertisedServices }) return null
            val data = manufacturerData ?: ByteArray(0)
            val pairingService = Fuji.ADV_SECURE_PAIRING in services
            if (pairingService || Fuji.ADV_SECURE_PAIRED in services) {
                val serial = data.takeIf { it.size == 1 + SERIAL_LENGTH }?.copyOfRange(1, data.size)
                return FujiAdvertisement(pairingService, secure = true, serial = serial?.let(::Bytes))
            }
            // UNVERIFIED: that an X100V outside pairing mode stops sending type 0x02 with a token.
            // furble only pairs with such advertisements; Fudge accepts any with manufacturer data.
            // Check discover() with the camera on but not in its pairing menu.
            val token = data
                .takeIf { it.size == 1 + TOKEN_LENGTH && it[0] == TYPE_TOKEN }
                ?.copyOfRange(1, data.size)
            return FujiAdvertisement(token != null, secure = false, token = token?.let(::Bytes))
        }
    }
}

/** A byte string with value equality. Prints only its length: tokens and serials must not reach the log. */
internal class Bytes(val array: ByteArray) {
    val hex get() = array.toHex()

    override fun equals(other: Any?) = other is Bytes && array.contentEquals(other.array)
    override fun hashCode() = array.contentHashCode()
    override fun toString() = array.describeHidden()

    companion object {
        fun fromHex(hex: String) =
            Bytes(ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() })
    }
}

internal data class GeoFix(
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double?,
    /** As the camera gets it. */
    val timeMillis: Long,
    /** Radius in which the phone is with 68 % probability; null if unknown. */
    val accuracyMeters: Float? = null,
    /** When this was measured by the phone's own clock, which may differ from the satellites' time. */
    val measuredMillis: Long = timeMillis,
)

/** Encoders and decoders for the camera's characteristics. All numbers are little-endian. */
internal object FujiCodec {
    val SHUTTER_COMMAND = byteArrayOf(1, 0)
    val SHUTTER_RELEASE = byteArrayOf(0, 0)
    val SHUTTER_FULL = byteArrayOf(2, 0)
    val SHUTTER_HALF = byteArrayOf(3, 0)
    val WIFI_START = byteArrayOf(4, 0)

    private const val MAX_NAME_LENGTH = 20

    /** The camera's status with the last byte replaced by 0x20, or null if it is malformed. */
    fun secureAcknowledgement(status: ByteArray): ByteArray? =
        if (status.size == 4) status.copyOf().also { it[3] = 0x20 } else null

    /** Printable ASCII only and short enough for one packet at the smallest MTU. */
    fun phoneName(name: String): String =
        name.filter { it in ' '..'~' }.trim().take(MAX_NAME_LENGTH).trim().ifEmpty { "Android" }

    fun time(time: LocalDateTime): ByteArray = buffer(7).putTime(time).array()

    fun geotag(fix: GeoFix, time: LocalDateTime): ByteArray = buffer(23)
        .putInt((fix.latitude * 1e7).roundToInt())
        .putInt((fix.longitude * 1e7).roundToInt())
        // UNVERIFIED: altitude unit. furble sends whole metres; Fudge has only a dummy 50000 that
        // may mean millimetres. Check the altitude in a geotagged photo's EXIF.
        .putInt((fix.altitudeMeters ?: 0.0).roundToInt())
        .putInt(0)
        .putTime(time)
        .array()

    fun uint16(value: Int): ByteArray = buffer(2).putShort(value.toShort()).array()

    /** First one or two bytes as a number, or null when empty. */
    fun number(value: ByteArray): Int? = when (value.size) {
        0 -> null
        1 -> value[0].toInt() and 0xff
        else -> (value[0].toInt() and 0xff) or ((value[1].toInt() and 0xff) shl 8)
    }

    /** Text up to the first NUL, or null when blank. */
    fun text(value: ByteArray): String? =
        value.decodeToString().substringBefore('\u0000').trim().ifEmpty { null }

    /** "X100V-1A2B" is an "X100V". */
    fun modelFromName(name: String): String? =
        name.replace(Regex("[-_ ][0-9A-Fa-f]{4,}$"), "").removePrefix("FUJIFILM-").trim().ifEmpty { null }

    private fun buffer(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun ByteBuffer.putTime(time: LocalDateTime) = this
        .putShort(time.year.toShort())
        .put(time.monthValue.toByte())
        .put(time.dayOfMonth.toByte())
        .put(time.hour.toByte())
        .put(time.minute.toByte())
        .put(time.second.toByte())
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

/** What must never appear in the diagnostics log: the user shares that file. */
private val hiddenCharacteristics = setOf(
    Fuji.password,
    Fuji.legacyToken,
    Fuji.geotag,
    // People name their phones after themselves, and the camera's names end in part of its serial number.
    Fuji.legacyIdentifier,
    Fuji.secureIdentifier,
    Fuji.deviceName,
    Fuji.ssid,
).map { it.characteristic }

/** Payload for the diagnostics log; only its length if it holds a location, a secret or a name. */
internal fun loggable(characteristic: UUID, value: ByteArray): String =
    if (characteristic in hiddenCharacteristics) value.describeHidden() else value.toHex()

private val identifying = Regex("([0-9A-Fa-f]{2}:){5}|[0-9A-Fa-f]{4,}$")

/**
 * A Bluetooth address or a camera's name for the diagnostics log, without what tells one camera from all
 * others: "…FF" of an address, which is enough to compare two, and "X100V-…" of a name.
 */
internal fun String.withoutIdentity(): String = replace(identifying, "…")

private fun ByteArray.describeHidden() = "($size bytes, hidden)"
