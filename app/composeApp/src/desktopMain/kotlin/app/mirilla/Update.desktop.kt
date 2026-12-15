package app.mirilla

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.system.exitProcess

private val os = System.getProperty("os.name").lowercase()

actual fun updateAssetName(version: String): String = when {
    "mac" in os -> "Mirilla-$version-mac-intel.zip"
    "win" in os -> "Mirilla-$version-windows.msi"
    else -> ""
}

// Fichero del programa en marcha: dentro de Mirilla.app en Mac, Mirilla.exe en Windows
private fun runningCommand() = ProcessHandle.current().info().command().orElse("")

actual suspend fun installUpdate(info: UpdateInfo, onStatus: (String) -> Unit) {
    val dir = File(System.getProperty("java.io.tmpdir"), "mirilla-update").apply { deleteRecursively(); mkdirs() }
    val file = File(dir, info.url.substringAfterLast('/'))
    onStatus("Descargando…")
    download(info.url, file) { onStatus("Descargando… $it %") }
    onStatus("Instalando…")
    withContext(Dispatchers.IO) {
        if ("mac" in os) installMac(file, dir) else installWindows(file)
    }
    exitProcess(0)
}

private fun installMac(zip: File, dir: File) {
    val command = runningCommand()
    val end = command.indexOf(".app/")
    require(end > 0) { "la app no está instalada como Mirilla.app" }
    val bundle = command.substring(0, end + 4)
    val unpacked = File(dir, "nueva").apply { mkdirs() }
    ProcessBuilder("ditto", "-x", "-k", zip.path, unpacked.path).inheritIO().start().waitFor()
    val fresh = File(unpacked, "Mirilla.app")
    require(fresh.exists()) { "el fichero descargado no es válido" }
    // Cuando esta app termine, el script cambia la carpeta y la abre otra vez
    val script = File(dir, "actualizar.sh")
    script.writeText(
        """
        #!/bin/sh
        while kill -0 ${ProcessHandle.current().pid()} 2>/dev/null; do sleep 0.5; done
        rm -rf "$bundle"
        cp -R "${fresh.path}" "$bundle"
        xattr -cr "$bundle" 2>/dev/null
        open "$bundle"
        """.trimIndent(),
    )
    ProcessBuilder("/bin/sh", "-c", "nohup /bin/sh '${script.path}' >/dev/null 2>&1 &").start()
}

private fun installWindows(msi: File) {
    val exe = runningCommand()
    // El instalador sustituye a la versión anterior; después se abre la app nueva
    ProcessBuilder("cmd", "/c", "msiexec /i \"${msi.path}\" /passive /norestart & start \"\" \"$exe\"").start()
}
