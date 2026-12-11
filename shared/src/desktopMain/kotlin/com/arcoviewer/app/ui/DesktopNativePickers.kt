package com.arcoviewer.app.ui

import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.UIManager

/**
 * Native OS file & folder pickers for Desktop (Windows, macOS, Linux).
 */
object DesktopNativePickers {
    private val lafInitialized = AtomicBoolean(false)

    private fun ensureSystemLookAndFeel() {
        if (lafInitialized.compareAndSet(false, true)) {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName())
            } catch (_: Throwable) {
            }
        }
    }

    fun pickFile(title: String, extensionFilter: String, owner: Frame? = null): File? {
        var result: File? = null
        val action = Runnable {
            val dialog = FileDialog(owner, title, FileDialog.LOAD).apply {
                setFilenameFilter { _, name -> name.endsWith(".$extensionFilter", ignoreCase = true) }
                file = "*.$extensionFilter"
                isVisible = true
            }
            val dir = dialog.directory
            val file = dialog.file
            dialog.dispose()
            if (!dir.isNullOrBlank() && !file.isNullOrBlank()) {
                result = File(dir, file)
            }
        }
        if (SwingUtilities.isEventDispatchThread()) {
            action.run()
        } else {
            SwingUtilities.invokeAndWait(action)
        }
        return result
    }

    fun pickFolder(title: String, owner: Frame? = null): File? {
        var result: File? = null
        val action = Runnable {
            ensureSystemLookAndFeel()
            val chooser = JFileChooser().apply {
                dialogTitle = title
                fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                isAcceptAllFileFilterUsed = false
            }
            if (chooser.showOpenDialog(owner) == JFileChooser.APPROVE_OPTION) {
                result = chooser.selectedFile
            }
        }
        if (SwingUtilities.isEventDispatchThread()) {
            action.run()
        } else {
            SwingUtilities.invokeAndWait(action)
        }
        return result
    }
}
