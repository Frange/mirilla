package app.mirilla

actual suspend fun unlockDebug(code: String): Boolean? = unlockDebugJvm(code)
