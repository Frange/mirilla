package app.mirilla

actual suspend fun findCameras(): List<String> = scanCameras()
