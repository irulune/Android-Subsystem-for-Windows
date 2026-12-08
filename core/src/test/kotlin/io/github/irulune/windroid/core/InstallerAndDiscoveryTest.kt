package io.github.irulune.windroid.core

import io.github.irulune.windroid.core.error.WinDroidError
import io.github.irulune.windroid.core.executable.FileFormat
import io.github.irulune.windroid.core.executable.PeResourceExtractor
import io.github.irulune.windroid.core.importing.ConfirmImportResult
import io.github.irulune.windroid.core.importing.ExecutableImporter
import io.github.irulune.windroid.core.importing.ImportCoordinator
import io.github.irulune.windroid.core.importing.StageAssessmentResult
import io.github.irulune.windroid.core.installer.InstallPhase
import io.github.irulune.windroid.core.installer.InstallRequest
import io.github.irulune.windroid.core.installer.InstallerCoordinator
import io.github.irulune.windroid.core.installer.WinePrefixManager
import io.github.irulune.windroid.core.library.JsonAppLibrary
import io.github.irulune.windroid.core.model.AppCategory
import io.github.irulune.windroid.core.model.ImportKind
import io.github.irulune.windroid.core.model.InstallationState
import io.github.irulune.windroid.core.model.PrefixConfig
import io.github.irulune.windroid.core.model.PrefixSharingMode
import io.github.irulune.windroid.core.runtime.ManagedProcessHandle
import io.github.irulune.windroid.core.runtime.ManagedWindowsRuntime
import io.github.irulune.windroid.core.runtime.RuntimeDirectoryLayout
import io.github.irulune.windroid.core.runtime.RuntimeLaunchSpec
import io.github.irulune.windroid.core.runtime.RuntimeProcessStarter
import io.github.irulune.windroid.core.shortcut.ShortcutResolution
import io.github.irulune.windroid.core.shortcut.ShortcutValidator
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InstallerAndDiscoveryTest {
    @get:Rule val folder = TemporaryFolder()

    private fun prepareMockRuntimeBinaries(layout: RuntimeDirectoryLayout) {
        layout.ensureBaseDirectories()
        val wine64 = layout.wine64Bin.apply { parentFile?.mkdirs(); writeText("#!/bin/sh\n") }
        val box64 = layout.box64Bin.apply { parentFile?.mkdirs(); writeText("#!/bin/sh\n") }
        wine64.setExecutable(true)
        box64.setExecutable(true)
    }

    private fun fakeMsiBytes(): ByteArray =
        intArrayOf(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1, 0x00, 0x00)
            .map { it.toByte() }
            .toByteArray()

    @Test fun rejectsInstallWithoutExplicitConfirmationAndHandlesMissingRuntime() = runTest {
        val root = folder.newFolder()
        val libRoot = File(root, "library")
        val runtimeRoot = File(root, "runtime")
        val importer = ExecutableImporter(libRoot, newId = { "app-setup" }, freeSpace = { Long.MAX_VALUE })
        val library = JsonAppLibrary(File(libRoot, "library.json"))
        val coordinator = ImportCoordinator(importer, library)

        val installerBytes = fakePe(trailer = "NullsoftInst")
        val staged = (coordinator.stageAndAssess("mytool-setup.exe", installerBytes.size.toLong(), null, {
            ByteArrayInputStream(installerBytes)
        }) as StageAssessmentResult.Ready).assessment.staged
        val profile = (coordinator.confirmImport(staged, "MyTool", AppCategory.UTILITIES, ImportKind.INSTALLER) as ConfirmImportResult.Saved).profile

        val layout = RuntimeDirectoryLayout(runtimeRoot)
        val runtime = ManagedWindowsRuntime(layout)
        val installer = InstallerCoordinator(library, importer, layout, runtime)

        assertFalse(installer.startInstall(InstallRequest(profile.id, confirmedByUser = false)))

        assertFalse(installer.startInstall(InstallRequest(profile.id, confirmedByUser = true)))
        val state = installer.installStates.value[profile.id]
        assertEquals(InstallPhase.FAILED, state?.phase)
        assertTrue(state?.error is WinDroidError.RuntimeUnavailable)
        assertTrue("Imported installer must stay preserved on failure", importer.fileFor(profile).isFile)

        library.load()
        assertEquals(InstallationState.FAILED, library.apps.value?.first()?.installState)
    }

    @Test fun executesExeAndMsiInstallersAndDiscoversMainExecutable() = runTest {
        val root = folder.newFolder()
        val libRoot = File(root, "library")
        val runtimeRoot = File(root, "runtime")
        val layout = RuntimeDirectoryLayout(runtimeRoot)
        prepareMockRuntimeBinaries(layout)

        var seq = 0
        val importer = ExecutableImporter(libRoot, newId = { "app-${++seq}" }, freeSpace = { Long.MAX_VALUE })
        val library = JsonAppLibrary(File(libRoot, "library.json"))
        val importCoordinator = ImportCoordinator(importer, library)

        val msiBytes = fakeMsiBytes()
        val msiStaged = (importCoordinator.stageAndAssess("viewer.msi", msiBytes.size.toLong(), null, {
            ByteArrayInputStream(msiBytes)
        }) as StageAssessmentResult.Ready).assessment.staged
        assertEquals(FileFormat.MSI, msiStaged.info.format)
        val msiProfile = (importCoordinator.confirmImport(msiStaged, "DocViewer", AppCategory.PRODUCTIVITY, ImportKind.INSTALLER) as ConfirmImportResult.Saved).profile

        val capturedSpecs = mutableListOf<RuntimeLaunchSpec>()
        val runtime = ManagedWindowsRuntime(layout)
        val starter = RuntimeProcessStarter { spec, onOutput ->
            capturedSpecs += spec
            val prefix = layout.prefixFor(msiProfile.effectivePrefixId())
            val installDir = File(prefix, "drive_c/Program Files/DocViewer").apply { mkdirs() }
            File(installDir, "unins000.exe").writeBytes(fakePe())
            val mainExe = File(installDir, "DocViewer.exe")
            mainExe.writeBytes(fakePe(subsystem = 2))
            val helperConsole = File(installDir, "crashpad_handler.exe")
            helperConsole.writeBytes(fakePe(subsystem = 3))

            onOutput("MSIEXEC: installing into C:\\Program Files\\DocViewer")
            object : ManagedProcessHandle {
                override val pid: Long = 2001L
                override fun writeInputLine(line: String): Boolean = true
                override suspend fun awaitExit(): Int = 0
                override fun destroy() {}
            }
        }

        val installer = InstallerCoordinator(
            library = library,
            importer = importer,
            layout = layout,
            runtime = runtime,
            processStarter = starter,
        )

        val started = installer.startInstall(
            InstallRequest(
                profileId = msiProfile.id,
                confirmedByUser = true,
                customInstallSubdir = "CustomApps/DocViewer",
                installerArguments = "/qb",
            ),
        )
        assertTrue(started)
        installer.awaitInstall(msiProfile.id)

        val installSpec = capturedSpecs.single()
        assertTrue(installSpec.command.contains("msiexec"))
        assertTrue(installSpec.command.contains("/i"))
        assertTrue(installSpec.command.contains("/qb"))
        assertEquals(layout.prefixFor(msiProfile.effectivePrefixId()).absolutePath, installSpec.environment["WINEPREFIX"])

        val finished = installer.installStates.value[msiProfile.id]
        assertEquals(InstallPhase.SUCCEEDED, finished?.phase)
        assertEquals("DocViewer.exe", finished?.selectedExecutable?.fileName)

        library.load()
        val updatedProfile = library.apps.value?.first { it.id == msiProfile.id }!!
        assertEquals(InstallationState.INSTALLED, updatedProfile.installState)
        assertEquals("drive_c/Program Files/DocViewer/DocViewer.exe", updatedProfile.launchExecutableRelativePath)
        assertTrue(updatedProfile.isReadyToLaunch())
        assertTrue(installer.readSavedInstallLog(updatedProfile).any { it.contains("MSIEXEC") })

        assertTrue(ShortcutValidator.resolve(updatedProfile.id, library, importer, layout) is ShortcutResolution.Valid)

        val altCandidate = updatedProfile.discoveredExecutables.first { it.fileName == "crashpad_handler.exe" }
        val switched = installer.selectLaunchExecutable(updatedProfile.id, altCandidate)!!
        assertEquals("drive_c/Program Files/DocViewer/crashpad_handler.exe", switched.launchExecutableRelativePath)
    }

    @Test fun preventsDuplicateConcurrentInstallAndHandlesCancellationAndNonZeroExit() = runTest {
        val root = folder.newFolder()
        val libRoot = File(root, "library")
        val runtimeRoot = File(root, "runtime")
        val layout = RuntimeDirectoryLayout(runtimeRoot)
        prepareMockRuntimeBinaries(layout)

        val importer = ExecutableImporter(libRoot, newId = { "dup-id" }, freeSpace = { Long.MAX_VALUE })
        val library = JsonAppLibrary(File(libRoot, "library.json"))
        val importCoordinator = ImportCoordinator(importer, library)
        val exeBytes = fakePe(trailer = "Inno Setup")
        val staged = (importCoordinator.stageAndAssess("app-setup.exe", exeBytes.size.toLong(), null, {
            ByteArrayInputStream(exeBytes)
        }) as StageAssessmentResult.Ready).assessment.staged
        val profile = (importCoordinator.confirmImport(staged, "EditorApp", AppCategory.DEVELOPMENT, ImportKind.INSTALLER) as ConfirmImportResult.Saved).profile

        val gate = CompletableDeferred<Int>()
        var destroyed = false
        val starter = RuntimeProcessStarter { _, onOutput ->
            onOutput("Extracting...")
            object : ManagedProcessHandle {
                override val pid: Long = 333L
                override fun writeInputLine(line: String): Boolean = true
                override suspend fun awaitExit(): Int = gate.await()
                override fun destroy() {
                    destroyed = true
                    gate.complete(-1)
                }
            }
        }

        val runtime = ManagedWindowsRuntime(layout)
        val installer = InstallerCoordinator(library, importer, layout, runtime, processStarter = starter)

        assertTrue(installer.startInstall(InstallRequest(profile.id, confirmedByUser = true)))
        assertFalse(installer.startInstall(InstallRequest(profile.id, confirmedByUser = true)))

        installer.cancelAndAwait(profile.id)
        assertTrue(destroyed)
        assertEquals(InstallPhase.CANCELLED, installer.installStates.value[profile.id]?.phase)
        assertTrue("User file preserved on cancel", importer.fileFor(profile).isFile)

        val failingStarter = RuntimeProcessStarter { _, onOutput ->
            onOutput("Fatal setup error 1603")
            object : ManagedProcessHandle {
                override val pid: Long = 444L
                override fun writeInputLine(line: String): Boolean = true
                override suspend fun awaitExit(): Int = 1603
                override fun destroy() {}
            }
        }
        val failInstaller = InstallerCoordinator(library, importer, layout, runtime, processStarter = failingStarter)
        assertTrue(failInstaller.startInstall(InstallRequest(profile.id, confirmedByUser = true)))
        failInstaller.awaitInstall(profile.id)

        val failState = failInstaller.installStates.value[profile.id]
        assertEquals(InstallPhase.FAILED, failState?.phase)
        assertTrue(failState?.error is WinDroidError.InstallerFailed)
        library.load()
        assertEquals(InstallationState.FAILED, library.apps.value?.first()?.installState)
        assertTrue("User file preserved on failed install", importer.fileFor(profile).isFile)
    }

    @Test fun uninstallProtectsSharedAndUnrelatedPrefixes() = runTest {
        val root = folder.newFolder()
        val libRoot = File(root, "library")
        val runtimeRoot = File(root, "runtime")
        val layout = RuntimeDirectoryLayout(runtimeRoot).apply { ensureBaseDirectories() }
        val prefixManager = WinePrefixManager(layout)

        var seq = 0
        val importer = ExecutableImporter(libRoot, newId = { "p-${++seq}" }, freeSpace = { Long.MAX_VALUE })
        val library = JsonAppLibrary(File(libRoot, "library.json"))
        val coordinator = ImportCoordinator(importer, library)
        val pe = fakePe()

        val s1 = (coordinator.stageAndAssess("suite-a.exe", pe.size.toLong(), null, { ByteArrayInputStream(pe) }) as StageAssessmentResult.Ready).assessment.staged
        val p1 = (coordinator.confirmImport(s1, "Suite A", AppCategory.PRODUCTIVITY, ImportKind.PROGRAM, allowDuplicate = true) as ConfirmImportResult.Saved).profile

        val s2 = (coordinator.stageAndAssess("suite-b.exe", pe.size.toLong(), null, { ByteArrayInputStream(pe) }) as StageAssessmentResult.Ready).assessment.staged
        val sharedConfig = PrefixConfig(prefixId = p1.effectivePrefixId(), sharingMode = PrefixSharingMode.SHARED_EXPLICIT, sharedWithNote = "Suite companion")
        val p2 = (coordinator.confirmImport(s2, "Suite B", AppCategory.PRODUCTIVITY, ImportKind.PROGRAM, allowDuplicate = true, prefix = sharedConfig) as ConfirmImportResult.Saved).profile

        val unrelatedPrefix = layout.prefixFor("unrelated-other").apply {
            mkdirs()
            File(this, "keep.txt").writeText("safe")
        }
        val sharedPrefixDir = prefixManager.preparePrefix(p1.id, p1.prefix!!)
        prefixManager.preparePrefix(p2.id, sharedConfig)

        val firstUninstall = prefixManager.uninstallApp(p1, library, importer)
        assertFalse(firstUninstall.prefixDeleted)
        assertEquals(listOf("Suite B"), firstUninstall.preservedSharedOwners)
        assertTrue(sharedPrefixDir.isDirectory)
        assertTrue(unrelatedPrefix.isDirectory)

        val secondUninstall = prefixManager.uninstallApp(p2, library, importer)
        assertTrue(secondUninstall.prefixDeleted)
        assertFalse(sharedPrefixDir.exists())
        assertTrue(unrelatedPrefix.isDirectory)
    }

    @Test fun extractsEmbeddedPngIconFromPeResourceSection() {
        val root = folder.newFolder()
        val exeWithIcon = File(root, "iconapp.exe")
        exeWithIcon.writeBytes(buildPeWithPngResource())

        val result = PeResourceExtractor.extractIcon(exeWithIcon, root, "extracted")
        assertTrue(result.hasIconResource)
        assertEquals("png", result.format)
        assertNotNull(result.extractedFile)
        assertTrue(result.extractedFile!!.isFile)
        val out = result.extractedFile!!.readBytes()
        assertEquals(0x89.toByte(), out[0])
        assertEquals('P'.code.toByte(), out[1])
    }

    private fun buildPeWithPngResource(): ByteArray {
        val peOffset = 128
        val optionalSize = 240
        val sectionOffset = peOffset + 24 + optionalSize
        val rsrcRva = 0x2000
        val rsrcFileOffset = 0x400
        val pngPayload = byteArrayOf(
            0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(),
            0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 'I'.code.toByte(), 'H'.code.toByte(), 'D'.code.toByte(), 'R'.code.toByte(),
        )

        val totalSize = rsrcFileOffset + 256
        val bytes = ByteArray(totalSize)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        bytes[0] = 'M'.code.toByte()
        bytes[1] = 'Z'.code.toByte()
        buf.putInt(0x3c, peOffset)
        buf.putInt(peOffset, 0x4550)
        buf.putShort(peOffset + 4, 0x8664.toShort())
        buf.putShort(peOffset + 6, 1.toShort())
        buf.putShort(peOffset + 20, optionalSize.toShort())
        buf.putShort(peOffset + 22, 0x0002.toShort())

        val optional = peOffset + 24
        buf.putShort(optional, 0x020b.toShort())
        buf.putShort(optional + 68, 2.toShort())
        val dirs = optional + 112
        buf.putInt(dirs - 4, 16)
        buf.putInt(dirs + 2 * 8, rsrcRva)
        buf.putInt(dirs + 2 * 8 + 4, 256)

        buf.putInt(sectionOffset + 8, 256)
        buf.putInt(sectionOffset + 12, rsrcRva)
        buf.putInt(sectionOffset + 16, 256)
        buf.putInt(sectionOffset + 20, rsrcFileOffset)

        buf.putShort(rsrcFileOffset + 14, 1.toShort())
        buf.putInt(rsrcFileOffset + 16, 3)
        buf.putInt(rsrcFileOffset + 20, (0x80000000L or 24L).toInt())

        buf.putShort(rsrcFileOffset + 24 + 14, 1.toShort())
        buf.putInt(rsrcFileOffset + 24 + 16, 1)
        buf.putInt(rsrcFileOffset + 24 + 20, 48)

        buf.putInt(rsrcFileOffset + 48, rsrcRva + 64)
        buf.putInt(rsrcFileOffset + 52, pngPayload.size)
        pngPayload.copyInto(bytes, rsrcFileOffset + 64)

        return bytes
    }
}
