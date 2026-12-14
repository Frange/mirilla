package app.mirilla

import androidx.compose.runtime.Composable

/** En el ordenador no hay avisos en segundo plano. */
@Composable
actual fun rememberAlerts(onMessage: (String) -> Unit): Alerts? = null
