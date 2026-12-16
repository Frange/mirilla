package app.mirilla

actual suspend fun fetchHomeConfig(): CameraConfig? = loadHomeConfig()
