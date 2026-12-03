package com.safedb.ui

import java.awt.Component
import java.io.File
import javax.swing.filechooser.FileNameExtensionFilter

internal fun normalizeRecipeSaveFile(file: File): File =
    if (file.name.endsWith(".json", ignoreCase = true)) file
    else File("${file.path}.safedb-recipe.json")

internal fun chooseRecipeFile(
    open: Boolean,
    suggestedName: String = "explore-recipe",
    parent: Component? = null,
): File? {
    val safeName = sanitizeFileNameSegment(suggestedName, "explore-recipe")
    return chooseAppFile(
        open = open,
        title = if (open) "Import Explore recipe" else "Export Explore recipe",
        suggestedFileName = if (open) null else "$safeName.safedb-recipe.json",
        extensionFilter = FileNameExtensionFilter("Safe-DB recipes (*.json)", "json"),
        parent = parent,
        normalizeSaveFile = ::normalizeRecipeSaveFile,
    )
}
