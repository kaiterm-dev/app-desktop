package dev.kaiterm.desktop

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.GraphicsEnvironment
import java.awt.MouseInfo
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.geom.Point2D
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import javax.swing.JPanel
import javax.swing.JWindow
import javax.swing.SwingUtilities
import javax.swing.Timer

internal class StartupSplash private constructor(private val window: JWindow, private val timer: Timer) {
    fun close() = SwingUtilities.invokeLater { timer.stop(); window.dispose() }

    companion object {
        fun show(): StartupSplash {
            lateinit var splash: StartupSplash
            SwingUtilities.invokeAndWait {
                val window = JWindow()
                val screen = (MouseInfo.getPointerInfo()?.device ?: GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice).defaultConfiguration.bounds
                val width = minOf(720, screen.width - 40)
                val height = minOf(480, screen.height - 40, width * 2 / 3)
                val panel = SplashPanel()
                val timer = Timer(16) { panel.angle = (panel.angle + 6) % 360; panel.repaint() }
                window.contentPane = panel
                window.setSize(width, height)
                window.setLocation(screen.x + (screen.width - width) / 2, screen.y + (screen.height - height) / 2)
                window.isAlwaysOnTop = true
                window.isVisible = true
                timer.start()
                splash = StartupSplash(window, timer)
            }
            return splash
        }
    }
}

private class SplashPanel : JPanel() {
    private val artwork = loadSplashImage("splashscreen.png")
    private val logo = loadSplashImage("icons/1024x1024.png")
    var angle = 0

    override fun paintComponent(graphics: Graphics) {
        val g = graphics.create() as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        g.color = Color(2, 8, 23)
        g.fillRect(0, 0, width, height)
        artwork?.let { g.drawImage(it, 0, 0, width, height, null) }
        g.paint = RadialGradientPaint(Point2D.Float(width / 2f, height / 2f), maxOf(width, height) * 0.72f,
            floatArrayOf(0f, 0.72f, 1f), arrayOf(Color(2, 8, 23, 20), Color(2, 8, 23, 66), Color(2, 8, 23, 133)))
        g.fillRect(0, 0, width, height)
        val logoSize = 116
        logo?.let { g.drawImage(it, (width - logoSize) / 2, height / 2 - 120, logoSize, logoSize, null) }
        g.color = Color(240, 246, 252)
        g.font = Font("SansSerif", Font.BOLD, 28)
        drawCentered(g, "KaiTerm", height / 2 + 40)
        g.color = Color(157, 177, 206)
        g.font = Font("SansSerif", Font.PLAIN, 13)
        drawCentered(g, "Loading your connections…", height / 2 + 65)
        val spinnerX = width / 2
        val spinnerY = height / 2 + 105
        g.stroke = BasicStroke(2f)
        g.color = Color(157, 177, 206, 60)
        g.drawOval(spinnerX - 11, spinnerY - 11, 22, 22)
        g.color = Color(46, 169, 255)
        g.drawArc(spinnerX - 11, spinnerY - 11, 22, 22, angle, 100)
        g.dispose()
    }

    private fun drawCentered(g: Graphics2D, text: String, y: Int) {
        g.drawString(text, (width - g.fontMetrics.stringWidth(text)) / 2, y)
    }
}

private fun loadSplashImage(resource: String): BufferedImage? = runCatching {
    checkNotNull(Thread.currentThread().contextClassLoader.getResourceAsStream(resource)).use(ImageIO::read)
}.getOrNull()
