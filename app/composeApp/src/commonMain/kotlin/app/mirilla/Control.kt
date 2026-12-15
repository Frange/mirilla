package app.mirilla

/** Control local de la cámara por el protocolo de Tuya. Los valores son Boolean, Int o String. */
interface CameraControl {
    suspend fun read(): Map<Int, Any>
    suspend fun write(dp: Int, value: Any)
}

expect fun createCameraControl(host: String, deviceId: String, localKey: String): CameraControl

/** Números de función (DP) que ha declarado esta cámara. */
object Dp {
    const val INDICATOR = 101
    const val FLIP = 103
    const val OSD = 104
    const val PRIVACY = 105
    const val MOTION_SENSITIVITY = 106
    const val WDR = 107
    const val NIGHT_VISION = 108
    const val PTZ_STOP = 116
    const val PTZ_MOVE = 119
    const val MOTION_DETECTION = 134
    const val SOUND_DETECTION = 139
    const val SOUND_SENSITIVITY = 140
    const val RECORD = 150
    const val OBJECT_OUTLINE = 198
    const val ALARM = 159
    const val VOLUME = 160
    const val TRACKING = 161
    const val PEOPLE_FILTER = 170
    const val ANTI_FLICKER = 188
}
