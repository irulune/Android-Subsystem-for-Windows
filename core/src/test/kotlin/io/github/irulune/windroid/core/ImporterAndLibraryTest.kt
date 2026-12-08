package io.github.irulune.windroid.core

import io.github.irulune.windroid.core.error.ErrorLog
import io.github.irulune.windroid.core.error.WinDroidError
import io.github.irulune.windroid.core.importing.ExecutableImporter
import io.github.irulune.windroid.core.importing.StageResult
import io.github.irulune.windroid.core.library.JsonAppLibrary
import io.github.irulune.windroid.core.library.matching
import io.github.irulune.windroid.core.model.AppCategory
import io.github.irulune.windroid.core.model.ImportKind
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImporterAndLibraryTest {
    @get:Rule val folder = TemporaryFolder()

    private suspend fun ExecutableImporter.stageBytes(name: String, bytes: ByteArray) =
        stage(name, bytes.size.toLong(), { ByteArrayInputStream(bytes) })

    @Test fun importsConfirmsAndPersists() = runTest {
        val root = folder.newFolder()
        val importer = ExecutableImporter(root, newId = { "one" }, freeSpace = { Long.MAX_VALUE })
        val bytes = fakePe()

        val staged = (importer.stageBytes("npp.8.7.Installer.x64.exe", bytes) as StageResult.Staged).staged
        assertEquals("Notepad++", staged.suggestedName)
        assertEquals(ImportKind.INSTALLER, staged.suggestedKind)
        val expected = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals(expected, staged.sha256)

        val profile = importer.confirm(staged, "  ", AppCategory.DEVELOPMENT, ImportKind.INSTALLER)
        assertEquals("Notepad++", profile.name)
        assertTrue(importer.fileFor(profile).isFile)

        val file = File(root, "library.json")
        JsonAppLibrary(file).save(profile)
        val reloaded = JsonAppLibrary(file).apply { load() }
        assertEquals(listOf(profile), reloaded.apps.value)
        assertEquals(1, reloaded.apps.value!!.matching("note", AppCategory.DEVELOPMENT).size)
        assertEquals(0, reloaded.apps.value!!.matching("note", AppCategory.GAMES).size)

        reloaded.remove(profile.id)
        importer.deleteFiles(profile)
        assertEquals(emptyList<Any>(), reloaded.apps.value)
        assertFalse(importer.fileFor(profile).exists())
    }

    @Test fun refusesWrongFilesAndLeavesNothingBehind() = runTest {
        val root = folder.newFolder()
        val importer = ExecutableImporter(root, newId = { "two" }, freeSpace = { Long.MAX_VALUE })

        assertTrue(importer.stageBytes("photo.zip", fakePe()) is StageResult.Failed)
        assertTrue(importer.stageBytes("broken.exe", "nope".toByteArray()) is StageResult.Failed)
        assertFalse(File(root, "staging/two").exists())
    }

    @Test fun reportsFullStorage() = runTest {
        val importer = ExecutableImporter(folder.newFolder(), freeSpace = { 10L })
        val result = importer.stageBytes("a.exe", fakePe()) as StageResult.Failed
        assertTrue(result.error is WinDroidError.NotEnoughStorage)
    }

    @Test fun backsUpACorruptLibrary() = runTest {
        val file = folder.newFile("library.json").apply { writeText("{not json") }
        var backup: File? = null
        val library = JsonAppLibrary(file, onCorrupt = { copy, _ -> backup = copy })
        library.load()
        assertEquals(emptyList<Any>(), library.apps.value)
        assertEquals("{not json", backup!!.readText())
    }

    @Test fun errorLogKeepsTheNewestEntries() {
        val file = File(folder.newFolder(), "errors.json")
        val log = ErrorLog(file, capacity = 2)
        listOf("a", "b", "c").forEach { log.record(WinDroidError.UnsupportedFile(it)) }
        assertEquals(listOf("c", "b"), ErrorLog(file).entries.value.map { it.message })
    }
}
