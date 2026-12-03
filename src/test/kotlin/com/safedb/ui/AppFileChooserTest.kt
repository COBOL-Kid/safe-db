package com.safedb.ui

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AppFileChooserTest {
    @Test
    fun openModeApprovesExistingFileWithoutPrompting() {
        val tempDir = Files.createTempDirectory("safedb-chooser-open").toFile()
        try {
            val existing = File(tempDir, "existing.csv").apply { writeText("a,b\n") }
            var prompted = false

            val approved =
                shouldApproveSaveSelection(
                    open = true,
                    selected = existing,
                    normalizeSaveFile = { normalizeExportFile(it, "csv") },
                    confirmOverwrite = {
                        prompted = true
                        false
                    },
                )

            assertTrue(approved)
            assertFalse(prompted)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun nullSelectionOrMissingTargetApprovesWithoutPrompting() {
        val tempDir = Files.createTempDirectory("safedb-chooser-missing").toFile()
        try {
            var prompted = false

            assertTrue(
                shouldApproveSaveSelection(
                    open = false,
                    selected = null,
                    confirmOverwrite = {
                        prompted = true
                        false
                    },
                ),
            )
            assertTrue(
                shouldApproveSaveSelection(
                    open = false,
                    selected = File(tempDir, "fresh"),
                    normalizeSaveFile = { normalizeExportFile(it, "csv") },
                    confirmOverwrite = {
                        prompted = true
                        false
                    },
                ),
            )
            assertFalse(prompted)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun saveModeChecksNormalizedTargetBeforeConfirmingAndHonorsUserChoice() {
        val tempDir = Files.createTempDirectory("safedb-chooser-save").toFile()
        try {
            val existing = File(tempDir, "sales.csv").apply { writeText("a,b\n") }
            val bareSelection = File(tempDir, "sales")
            val promptedFiles = mutableListOf<File>()

            val declined =
                shouldApproveSaveSelection(
                    open = false,
                    selected = bareSelection,
                    normalizeSaveFile = { normalizeExportFile(it, "csv") },
                    confirmOverwrite = { target ->
                        promptedFiles += target
                        false
                    },
                )
            val confirmed =
                shouldApproveSaveSelection(
                    open = false,
                    selected = bareSelection,
                    normalizeSaveFile = { normalizeExportFile(it, "csv") },
                    confirmOverwrite = { target ->
                        promptedFiles += target
                        true
                    },
                )

            assertFalse(declined)
            assertTrue(confirmed)
            assertEquals(listOf(existing, existing), promptedFiles)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun normalizersPreserveMatchingExtensionsCaseInsensitivelyAndAppendOtherwise() {
        assertEquals(
            File("/tmp/demo.json"),
            normalizeRecipeSaveFile(File("/tmp/demo.json")),
        )
        assertEquals(
            File("/tmp/demo.JSON"),
            normalizeRecipeSaveFile(File("/tmp/demo.JSON")),
        )
        assertEquals(
            File("/tmp/demo.safedb-recipe.json"),
            normalizeRecipeSaveFile(File("/tmp/demo")),
        )

        assertEquals(
            File("/tmp/report.csv"),
            normalizeExportFile(File("/tmp/report.csv"), "csv"),
        )
        assertEquals(
            File("/tmp/report.CSV"),
            normalizeExportFile(File("/tmp/report.CSV"), "csv"),
        )
        assertEquals(
            File("/tmp/report.png"),
            normalizeExportFile(File("/tmp/report"), "png"),
        )
    }
}
