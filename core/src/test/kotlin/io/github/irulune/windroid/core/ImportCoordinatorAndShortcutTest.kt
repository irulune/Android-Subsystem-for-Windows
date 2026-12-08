package io.github.irulune.windroid.core

import io.github.irulune.windroid.core.error.WinDroidError
import io.github.irulune.windroid.core.importing.DuplicateKind
import io.github.irulune.windroid.core.importing.ExecutableImporter
import io.github.irulune.windroid.core.importing.ImportCoordinator
import io.github.irulune.windroid.core.importing.StageAssessmentResult
import io.github.irulune.windroid.core.importing.ConfirmImportResult
import io.github.irulune.windroid.core.library.JsonAppLibrary
import io.github.irulune.windroid.core.model.AppCategory
import io.github.irulune.windroid.core.model.ImportKind
import io.github.irulune.windroid.core.shortcut.ShortcutResolution
import io.github.irulune.windroid.core.shortcut.ShortcutValidator
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImportCoordinatorAndShortcutTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun detectsDuplicateExecutableAndValidatesShortcuts() = runTest {
        val root = folder.newFolder()
        var seq = 0
        val importer = ExecutableImporter(root, newId = { "id-${++seq}" }, freeSpace = { Long.MAX_VALUE })
        val library = JsonAppLibrary(File(root, "library.json"))
        val coordinator = ImportCoordinator(importer, library)
        val pe = fakePe()

        val firstStage = coordinator.stageAndAssess("npp.exe", pe.size.toLong(), null, { ByteArrayInputStream(pe) })
        val staged1 = (firstStage as StageAssessmentResult.Ready).assessment.staged
        val saved1 = (coordinator.confirmImport(staged1, "Notepad++", AppCategory.DEVELOPMENT, ImportKind.PROGRAM) as ConfirmImportResult.Saved).profile

        // Valid shortcut resolves cleanly
        assertTrue(ShortcutValidator.resolve(saved1.id, library, importer) is ShortcutResolution.Valid)

        // Second import with identical bytes flags exact duplicate
        val secondStage = coordinator.stageAndAssess("copy.exe", pe.size.toLong(), null, { ByteArrayInputStream(pe) })
        val secondAssessment = (secondStage as StageAssessmentResult.Ready).assessment
        assertEquals(DuplicateKind.EXACT_SHA256, secondAssessment.duplicate?.kind)

        val blocked = coordinator.confirmImport(secondAssessment.staged, "Copy", AppCategory.OTHER, ImportKind.PROGRAM)
        assertTrue((blocked as ConfirmImportResult.Failed).error is WinDroidError.DuplicateExecutable)

        // Deleting app invalidates shortcut gracefully
        coordinator.deleteApp(saved1)
        val missingShortcut = ShortcutValidator.resolve(saved1.id, library, importer)
        assertTrue(missingShortcut is ShortcutResolution.Invalid)
        assertEquals("SHORTCUT_INVALID", (missingShortcut as ShortcutResolution.Invalid).error.code)
    }
}
