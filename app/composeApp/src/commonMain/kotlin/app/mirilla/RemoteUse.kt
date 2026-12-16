package app.mirilla

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Cierto mientras la app está fuera de casa y usa el túnel (datos del móvil). */
var remoteActive by mutableStateOf(false)

fun formatBytes(bytes: Long): String = when {
    bytes < 1_000_000 -> "${bytes / 1000} KB"
    bytes < 1_000_000_000 -> "%.1f MB".format(bytes / 1e6)
    else -> "%.2f GB".format(bytes / 1e9)
}
