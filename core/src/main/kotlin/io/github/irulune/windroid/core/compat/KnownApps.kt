package io.github.irulune.windroid.core.compat

import io.github.irulune.windroid.core.model.AppCategory

enum class CompatibilityLevel(val label: String) {
    GOOD_CANDIDATE("Good candidate"),
    UNTESTED("Untested"),
    CHALLENGING("Challenging"),
    UNLIKELY("Unlikely to work"),
}

/** Observed verification status on actual WinDroid builds. Never mark confirmed without device testing. */
enum class CompatibilityStatus(val label: String) {
    CONFIRMED_WORKING("Confirmed working"),
    PARTIALLY_WORKING("Partially working"),
    EXPERIMENTAL("Experimental"),
    UNSUPPORTED("Unsupported"),
    NOT_TESTED("Not tested"),
}

/** A pre-test expectation about a popular app. None of these has been run on WinDroid. */
data class KnownApp(
    val displayName: String,
    val category: AppCategory,
    val level: CompatibilityLevel,
    val note: String,
    val memoryHeavy: Boolean,
    val filePattern: Regex,
    val status: CompatibilityStatus = CompatibilityStatus.NOT_TESTED,
    val targetFpsHint: Int = 30,
)

object KnownApps {
    private fun app(
        name: String,
        category: AppCategory,
        level: CompatibilityLevel,
        pattern: String,
        note: String,
        memoryHeavy: Boolean = false,
        status: CompatibilityStatus = CompatibilityStatus.NOT_TESTED,
        targetFpsHint: Int = if (category == AppCategory.CREATIVE) 60 else 30,
    ) = KnownApp(name, category, level, note, memoryHeavy, Regex(pattern), status, targetFpsHint)

    private val all = listOf(
        app(
            "Notepad++", AppCategory.DEVELOPMENT, CompatibilityLevel.GOOD_CANDIDATE,
            """^(npp[._-]|notepad\+\+)""",
            "A small native Win32 editor with a long history under Wine. A good first test.",
        ),
        app(
            "7-Zip", AppCategory.UTILITIES, CompatibilityLevel.GOOD_CANDIDATE,
            """^(7z\d|7zfm|7zip|7-zip)""",
            "A small native Win32 utility with few dependencies. A good first test.",
        ),
        app(
            "SumatraPDF", AppCategory.UTILITIES, CompatibilityLevel.GOOD_CANDIDATE,
            """^sumatrapdf""",
            "Lightweight native Win32 PDF reader with minimal GPU requirements.",
        ),
        app(
            "PuTTY", AppCategory.UTILITIES, CompatibilityLevel.GOOD_CANDIDATE,
            """^putty""",
            "Small native Win32 SSH/terminal client with low memory usage.",
        ),
        app(
            "Visual Studio Code", AppCategory.DEVELOPMENT, CompatibilityLevel.CHALLENGING,
            """^(vscode|code$)""",
            "An Electron (Chromium) app: memory-hungry under emulation and likely to need " +
                "sandbox and GPU workarounds.",
            memoryHeavy = true,
        ),
        app(
            "Visual Studio", AppCategory.DEVELOPMENT, CompatibilityLevel.UNLIKELY,
            """^(vs_|devenv|visualstudio)""",
            "The Visual Studio IDE and its installer are not known to work under Wine.",
            memoryHeavy = true,
            status = CompatibilityStatus.UNSUPPORTED,
        ),
        app(
            "Android Studio", AppCategory.DEVELOPMENT, CompatibilityLevel.UNLIKELY,
            """^(android-studio|studio64|studio$)""",
            "A very large Java IDE that wants more memory than a 6 GB phone can spare under emulation.",
            memoryHeavy = true,
        ),
        app(
            "IntelliJ IDEA", AppCategory.DEVELOPMENT, CompatibilityLevel.CHALLENGING,
            """^idea(iu|ic|64|-\d|$)""",
            "A large Java IDE. Expect heavy memory pressure and slow indexing on 6 GB devices.",
            memoryHeavy = true,
        ),
        app(
            "PyCharm", AppCategory.DEVELOPMENT, CompatibilityLevel.CHALLENGING,
            """^pycharm""",
            "A large Java IDE. Expect heavy memory pressure and slow indexing under emulation.",
            memoryHeavy = true,
        ),
        app(
            "Obsidian", AppCategory.PRODUCTIVITY, CompatibilityLevel.CHALLENGING,
            """^obsidian""",
            "An Electron app. Obsidian's native Android app will be much faster.",
            memoryHeavy = true,
        ),
        app(
            "GIMP", AppCategory.CREATIVE, CompatibilityLevel.CHALLENGING,
            """^gimp""",
            "GTK image editor; may run under WineD3D/GDI on 6 GB RAM with canvas limits.",
            memoryHeavy = true,
            targetFpsHint = 60,
        ),
        app(
            "Paint.NET", AppCategory.CREATIVE, CompatibilityLevel.CHALLENGING,
            """^paintdotnet""",
            "Requires .NET desktop runtime and Direct2D/DirectWrite support.",
            memoryHeavy = true,
            targetFpsHint = 60,
        ),
        app(
            "Krita", AppCategory.CREATIVE, CompatibilityLevel.CHALLENGING,
            """^krita""",
            "Qt/OpenGL creative painting suite; high memory usage on 6 GB devices.",
            memoryHeavy = true,
            targetFpsHint = 60,
        ),
        app(
            "VLC Media Player", AppCategory.UTILITIES, CompatibilityLevel.GOOD_CANDIDATE,
            """^vlc""",
            "Native Win32 media player; video decode relies on CPU unless hardware paths are bridged.",
        ),
        app(
            "OBS Studio", AppCategory.CREATIVE, CompatibilityLevel.UNLIKELY,
            """^obs(-studio|64|32|$)""",
            "Relies on Direct3D 11 and Windows capture APIs, and can't capture the Android " +
                "screen from inside Wine.",
            status = CompatibilityStatus.UNSUPPORTED,
        ),
        app(
            "Microsoft Office", AppCategory.PRODUCTIVITY, CompatibilityLevel.UNLIKELY,
            """^(officesetup|winword|excel|powerpnt)""",
            "Current Microsoft 365 installers generally fail under stock Wine. Some older " +
                "Office releases work.",
            memoryHeavy = true,
        ),
    )

    fun allEntries(): List<KnownApp> = all

    fun match(fileName: String): KnownApp? {
        val stem = fileName.substringBeforeLast('.').lowercase()
        return all.firstOrNull { it.filePattern.containsMatchIn(stem) }
    }

    fun statusFor(fileName: String): CompatibilityStatus =
        match(fileName)?.status ?: CompatibilityStatus.NOT_TESTED
}
