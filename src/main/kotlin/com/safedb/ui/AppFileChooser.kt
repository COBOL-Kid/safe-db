package com.safedb.ui

import androidx.compose.runtime.staticCompositionLocalOf
import com.safedb.loadAppWindowIconImage
import java.awt.Component
import java.awt.Window
import java.io.File
import javax.swing.JDialog
import javax.swing.JFileChooser
import javax.swing.JOptionPane
import javax.swing.filechooser.FileNameExtensionFilter

val LocalAppWindow = staticCompositionLocalOf<Window?> { null }

private var lastChooserDirectory: File? = null

internal fun sanitizeFileNameSegment(raw: String, fallback: String): String =
    raw.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { fallback }

internal fun shouldApproveSaveSelection(
    open: Boolean,
    selected: File?,
    normalizeSaveFile: (File) -> File = { it },
    confirmOverwrite: (File) -> Boolean,
): Boolean {
    if (open || selected == null) return true
    val target = normalizeSaveFile(selected)
    if (!target.exists()) return true
    return confirmOverwrite(target)
}

internal fun chooseAppFile(
    open: Boolean,
    title: String,
    suggestedFileName: String? = null,
    extensionFilter: FileNameExtensionFilter? = null,
    parent: Component? = null,
    normalizeSaveFile: (File) -> File = { it },
): File? {
    val chooser =
        object : JFileChooser() {
                override fun createDialog(parent: Component?): JDialog =
                    super.createDialog(parent).apply {
                        iconImages = listOf(loadAppWindowIconImage())
                    }

                override fun approveSelection() {
                    val approved =
                        shouldApproveSaveSelection(
                            open = open,
                            selected = selectedFile,
                            normalizeSaveFile = normalizeSaveFile,
                            confirmOverwrite = { target ->
                                JOptionPane.showConfirmDialog(
                                    this,
                                    "Overwrite existing file \"${target.name}\"?",
                                    "Confirm overwrite",
                                    JOptionPane.YES_NO_OPTION,
                                    JOptionPane.WARNING_MESSAGE,
                                ) == JOptionPane.YES_OPTION
                            },
                        )
                    if (approved) super.approveSelection()
                }
            }
            .apply {
                dialogTitle = title
                lastChooserDirectory?.takeIf { it.isDirectory }?.let { currentDirectory = it }
                if (suggestedFileName != null) {
                    selectedFile = File(currentDirectory, suggestedFileName)
                }
                if (extensionFilter != null) {
                    fileFilter = extensionFilter
                }
            }
    val result = if (open) chooser.showOpenDialog(parent) else chooser.showSaveDialog(parent)
    if (result != JFileChooser.APPROVE_OPTION) return null
    val selected = chooser.selectedFile ?: return null
    val resolved = if (open) selected else normalizeSaveFile(selected)
    (resolved.parentFile ?: chooser.currentDirectory)
        ?.takeIf { it.isDirectory }
        ?.let { lastChooserDirectory = it }
    return resolved
}
