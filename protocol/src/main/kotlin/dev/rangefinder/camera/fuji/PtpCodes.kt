// Codes from petabyt/fudge (libfuji/lib/fujiptp.h), hkr/fuji-cam-wifi-tool and gphoto/libgphoto2.
package dev.rangefinder.camera.fuji

/** Operation codes. */
internal object Op {
    const val OPEN_SESSION = 0x1002
    const val CLOSE_SESSION = 0x1003
    const val GET_OBJECT_INFO = 0x1008
    const val GET_THUMB = 0x100A
    const val INITIATE_CAPTURE = 0x100E
    const val GET_PROP_DESCRIPTOR = 0x1014
    const val GET_PROP = 0x1015
    const val SET_PROP = 0x1016
    const val TERMINATE_OPEN_CAPTURE = 0x1018
    const val GET_PARTIAL_OBJECT = 0x101B
    const val INITIATE_OPEN_CAPTURE = 0x101C
    const val START_MOVIE = 0x9020
    const val STOP_MOVIE = 0x9021
    const val GET_CAPTURE_PREVIEW = 0x9022
    const val LOCK_S1 = 0x9026
    const val UNLOCK_S1 = 0x9027
    const val GET_PROPERTY_DESCRIPTORS = 0x902B
    const val STEP_SHUTTER_SPEED = 0x902C
    const val STEP_F_NUMBER = 0x902D
    const val STEP_EXPOSURE_BIAS = 0x902E
    const val GET_FILTER_PROPS = 0x9050
    const val GET_IMPORT_DATES = 0x9053
    const val GET_PREVIEW_OBJECT_INFO = 0x9054
    const val GET_PREVIEW_THUMB = 0x9055

    /** Reading twice is harmless, so these are sent again when the camera ignores them. */
    val repeatable = setOf(GET_OBJECT_INFO, GET_THUMB, GET_PROP, GET_PARTIAL_OBJECT)

    fun name(code: Int): String = when (code) {
        OPEN_SESSION -> "OpenSession"
        CLOSE_SESSION -> "CloseSession"
        GET_OBJECT_INFO -> "GetObjectInfo"
        GET_THUMB -> "GetThumb"
        INITIATE_CAPTURE -> "InitiateCapture"
        GET_PROP_DESCRIPTOR -> "GetPropDescriptor"
        GET_PROP -> "GetProp"
        SET_PROP -> "SetProp"
        TERMINATE_OPEN_CAPTURE -> "TerminateOpenCapture"
        GET_PARTIAL_OBJECT -> "GetPartialObject"
        INITIATE_OPEN_CAPTURE -> "InitiateOpenCapture"
        START_MOVIE -> "StartMovie"
        STOP_MOVIE -> "StopMovie"
        GET_CAPTURE_PREVIEW -> "GetCapturePreview"
        LOCK_S1 -> "LockS1"
        UNLOCK_S1 -> "UnlockS1"
        GET_PROPERTY_DESCRIPTORS -> "GetPropertyDescriptors"
        STEP_SHUTTER_SPEED -> "StepShutterSpeed"
        STEP_F_NUMBER -> "StepFNumber"
        STEP_EXPOSURE_BIAS -> "StepExposureBias"
        GET_FILTER_PROPS -> "GetFilterProps"
        GET_IMPORT_DATES -> "GetImportDates"
        GET_PREVIEW_OBJECT_INFO -> "GetPreviewObjectInfo"
        GET_PREVIEW_THUMB -> "GetPreviewThumb"
        else -> "Op"
    } + "(${hex(code)})"
}

/** Response codes. */
internal object Rc {
    const val OK = 0x2001
    const val GENERAL_ERROR = 0x2002
    const val OPERATION_NOT_SUPPORTED = 0x2005
    const val INVALID_OBJECT_HANDLE = 0x2009
    const val ACCESS_DENIED = 0x200F
    const val STORE_NOT_AVAILABLE = 0x2013
    const val DEVICE_BUSY = 0x2019
    const val INVALID_PROP_FORMAT = 0x201B
    const val INVALID_PROP_VALUE = 0x201C
    const val SESSION_ALREADY_OPEN = 0x201E

    fun name(code: Int): String = when (code) {
        OK -> "OK"
        GENERAL_ERROR -> "GeneralError"
        0x2003 -> "SessionNotOpen"
        OPERATION_NOT_SUPPORTED -> "OperationNotSupported"
        0x2006 -> "ParameterNotSupported"
        0x2007 -> "IncompleteTransfer"
        INVALID_OBJECT_HANDLE -> "InvalidObjectHandle"
        0x200A -> "PropNotSupported"
        0x200C -> "StoreFull"
        ACCESS_DENIED -> "AccessDenied"
        0x2010 -> "NoThumbnailPresent"
        STORE_NOT_AVAILABLE -> "StoreNotAvailable"
        DEVICE_BUSY -> "DeviceBusy"
        INVALID_PROP_FORMAT -> "InvalidPropFormat"
        INVALID_PROP_VALUE -> "InvalidPropValue"
        0x201D -> "InvalidParameter"
        SESSION_ALREADY_OPEN -> "SessionAlreadyOpen"
        else -> "?"
    } + "(${hex(code)})"
}

/** Codes seen on the event socket. */
internal object Ev {
    const val OBJECT_ADDED = 0x4002
    const val CAPTURE_COMPLETE = 0x400D
    const val FUJI_PREVIEW_AVAILABLE = 0xC001
    const val FUJI_OBJECT_ADDED = 0xC004
}

/** Device property codes. */
internal object Prop {
    const val WHITE_BALANCE = 0x5005
    const val F_NUMBER = 0x5007
    const val FOCUS_MODE = 0x500A
    const val FLASH_MODE = 0x500C
    const val EXPOSURE_TIME = 0x500D
    const val EXPOSURE_MODE = 0x500E
    const val EXPOSURE_BIAS = 0x5010
    const val SELF_TIMER = 0x5012
    const val FILM_SIMULATION = 0xD001
    const val DYNAMIC_RANGE = 0xD007
    const val LIVE_VIEW_ZOOM = 0xD01B
    const val IMAGE_QUALITY = 0xD018
    const val ISO = 0xD02A
    const val MOVIE_ISO = 0xD02B
    const val AUTO_IMAGE_ROTATION = 0xD108
    const val DETECT_IMAGE_ROTATION = 0xD109
    const val CROP_MODE = 0xD16F
    const val LIVE_VIEW_QUALITY = 0xD173
    const val LIVE_VIEW_SIZE = 0xD174
    const val FOCUS_POINT = 0xD17C
    const val RELEASE_MODE = 0xD201
    const val AF_STATUS = 0xD209

    /** Pseudo-property: reading it returns every property that changed since the last read. */
    const val EVENTS = 0xD212
    const val APERTURE_STEPS = 0xD218
    const val SHUTTER_STEPS = 0xD219
    const val DEVICE_ERROR = 0xD21B
    const val OBJECT_COUNT = 0xD222

    /** 1 makes object info and partial reads serve a reduced JPEG instead of the original. */
    const val COMPRESS_SMALL = 0xD226

    /** 0 (default) makes object info report a capped size; 1 reports the real one but is slow. */
    const val CORRECT_FILE_SIZE = 0xD227
    const val SHOTS_REMAINING = 0xD229
    const val MOVIE_TIME_REMAINING = 0xD22A
    const val UNKNOWN_D22B = 0xD22B
    const val SHUTTER_SPEED = 0xD240
    const val IMAGE_SIZE = 0xD241
    const val BATTERY = 0xD242
    const val STORAGE_ID = 0xD244
    const val EVF_AUTO_ROTATE = 0xD358
    const val OBJECT_COUNT_2 = 0xD401
    const val FILTERED_COUNT = 0xD620
    const val FILTERED_HANDLES = 0xD621
    const val CAMERA_STATE = 0xDF00
    const val CLIENT_STATE = 0xDF01
    const val GET_OBJECT_VERSION = 0xDF22
    const val REMOTE_VERSION = 0xDF24
    const val REMOTE_GET_OBJECT_VERSION = 0xDF25
    const val PHOTO_VIEW_EX_VERSION = 0xDF28
    const val REMOTE_EX_VERSION = 0xDF2A
}

/** Values of [Prop.CAMERA_STATE]. */
internal object CameraState {
    const val WAIT_FOR_ACCESS = 0
    const val MULTIPLE_TRANSFER = 1
    const val FULL_ACCESS = 2
    const val PC_AUTO_SAVE = 3
    const val REMOTE_ACCESS = 6
}

/** Values of [Prop.CLIENT_STATE]. */
internal object ClientState {
    const val VIEW_ALL = 2
    const val REMOTE = 5
    const val REMOTE_GALLERY = 11
    const val XAPP_GALLERY = 20
    const val XAPP_LIVE_VIEW = 22
}

internal fun hex(value: Int): String = "%04X".format(value)

internal fun hex(value: Long): String = "%X".format(value)

/** For the trace: at most [limit] bytes, never used on image data. */
internal fun hexDump(bytes: ByteArray, limit: Int = 256): String =
    bytes.take(limit).joinToString(" ") { "%02x".format(it) } +
        if (bytes.size > limit) " … (${bytes.size} bytes)" else ""
