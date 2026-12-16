package app.mirilla

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent

import kotlinx.coroutines.flow.MutableStateFlow

/** True con la app en pantalla. */
internal val appVisible = MutableStateFlow(false)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appContext = applicationContext
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { App() }
    }

    override fun onStart() {
        super.onStart()
        appVisible.value = true
    }

    override fun onDestroy() {
        // Al cerrar la app del todo (no al girar la pantalla) el túnel se baja enseguida
        if (isFinishing) RemoteTunnel.stop()
        super.onDestroy()
    }

    override fun onStop() {
        appVisible.value = false
        // Minimizar cierra el túnel (con 10 s de margen para los saltos cortos, como el permiso de VPN)
        window.decorView.postDelayed({ if (!appVisible.value) RemoteTunnel.stop() }, 10_000)
        super.onStop()
    }
}
