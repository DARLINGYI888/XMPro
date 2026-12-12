package teikengstudio.xmpro.desktop

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

private fun isServerRunning(port: Int): Boolean = runCatching {
    val conn = URL("http://127.0.0.1:$port/api/health").openConnection() as HttpURLConnection
    conn.connectTimeout = 400
    conn.readTimeout = 400
    conn.requestMethod = "GET"
    conn.responseCode == 200
}.getOrDefault(false)

fun main(args: Array<String>) {
    val noBrowser = args.contains("--no-browser")
    val noTray = args.contains("--no-tray")
    val portArg = args.firstOrNull { it.startsWith("--port=") }?.substringAfter('=')?.toIntOrNull() ?: 18923
    val dataDirArg = args.firstOrNull { it.startsWith("--data-dir=") }?.substringAfter('=')
        ?: System.getenv("XMPRO_DATA_DIR")

    if (dataDirArg.isNullOrBlank() && isServerRunning(portArg)) {
        if (!noBrowser) {
            TrayLauncher.openAppWindow("http://127.0.0.1:$portArg")
        }
        return
    }

    val dataDir = if (!dataDirArg.isNullOrBlank()) {
        File(dataDirArg).absoluteFile
    } else {
        val base = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("user.home")
        File(base, "XMProDesktop").absoluteFile
    }

    val container = DesktopContainer(dataDir)
    val latch = CountDownLatch(1)
    val stopping = AtomicBoolean(false)
    var serverRef: DesktopServer? = null

    val shutdown: () -> Unit = {
        if (stopping.compareAndSet(false, true)) {
            TrayLauncher.removeTray()
            runCatching { serverRef?.stop() }
            runCatching { container.close() }
            latch.countDown()
        }
    }

    Runtime.getRuntime().addShutdownHook(Thread { shutdown() })

    val server = DesktopServer(container, onShutdown = shutdown)
    serverRef = server
    val boundPort = server.start(portArg)
    val url = "http://127.0.0.1:$boundPort"
    println("XMPro Desktop running at $url (data: ${dataDir.absolutePath})")

    val usedNativeShell = if (!noBrowser) TrayLauncher.openAppWindow(url) else false
    if (!noTray && !usedNativeShell) {
        TrayLauncher.installTray(url, onExit = shutdown)
    }

    latch.await()
}
