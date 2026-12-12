package teikengstudio.xmpro.desktop

import java.awt.Color
import java.awt.Desktop
import java.awt.Font
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.RenderingHints
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.image.BufferedImage
import java.io.File
import java.net.URI

object TrayLauncher {
    private var trayIcon: TrayIcon? = null

    fun installTray(url: String, onExit: () -> Unit) {
        if (!SystemTray.isSupported()) return
        runCatching {
            val tray = SystemTray.getSystemTray()
            val popup = PopupMenu().apply {
                add(MenuItem("打开 XMPro 窗口").apply { addActionListener { openAppWindow(url) } })
                add(MenuItem("在默认浏览器中打开").apply { addActionListener { openDefaultBrowser(url) } })
                addSeparator()
                add(MenuItem("退出 XMPro").apply { addActionListener { onExit() } })
            }
            val icon = TrayIcon(createIconImage(), "XMPro 桌面版", popup).apply {
                isImageAutoSize = true
                addActionListener { openAppWindow(url) }
            }
            tray.add(icon)
            trayIcon = icon
        }
    }

    fun removeTray() {
        val icon = trayIcon ?: return
        trayIcon = null
        runCatching { SystemTray.getSystemTray().remove(icon) }
    }

    fun findNativeShell(): File? {
        val codeLoc = runCatching {
            File(TrayLauncher::class.java.protectionDomain.codeSource.location.toURI())
        }.getOrNull() ?: return null
        val installRoot = codeLoc.parentFile?.parentFile ?: return null
        val candidate = File(installRoot, "shell\\xmpro-shell.exe")
        return candidate.takeIf { it.isFile }
    }

    fun openAppWindow(url: String): Boolean {
        val nativeShell = findNativeShell()
        if (nativeShell != null) {
            runCatching {
                ProcessBuilder(nativeShell.absolutePath, url)
                    .directory(nativeShell.parentFile)
                    .start()
                return true
            }
        }
        val edgeCandidates = listOf(
            File("C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe"),
            File("C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe"),
            File(System.getenv("LOCALAPPDATA") ?: "", "Microsoft\\Edge\\Application\\msedge.exe"),
        )
        val chromeCandidates = listOf(
            File("C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe"),
            File("C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe"),
            File(System.getenv("LOCALAPPDATA") ?: "", "Google\\Chrome\\Application\\chrome.exe"),
        )
        val browser = (edgeCandidates + chromeCandidates).firstOrNull { it.isFile }
        if (browser != null) {
            runCatching {
                ProcessBuilder(
                    browser.absolutePath,
                    "--app=$url",
                    "--window-size=1180,760",
                ).start()
                return false
            }
        }
        openDefaultBrowser(url)
        return false
    }

    fun openDefaultBrowser(url: String) {
        runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI(url))
            }
        }
    }

    private fun createIconImage(): BufferedImage {
        val size = 32
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.color = Color(0xE5, 0x73, 0x73)
        g.fillRoundRect(2, 2, size - 4, size - 4, 10, 10)
        g.color = Color.WHITE
        g.font = Font("SansSerif", Font.BOLD, 14)
        val fm = g.fontMetrics
        val text = "XM"
        val x = (size - fm.stringWidth(text)) / 2
        val y = (size - fm.height) / 2 + fm.ascent
        g.drawString(text, x, y)
        g.dispose()
        return img
    }
}
