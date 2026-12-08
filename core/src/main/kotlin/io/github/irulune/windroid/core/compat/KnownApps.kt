package io.github.irulune.windroid.core.compat

import io.github.irulune.windroid.core.model.AppCategory

enum class CompatibilityLevel(val label: String) {
    GOOD_CANDIDATE("Good candidate"),
    UNTESTED("Untested"),
    CHALLENGING("Challenging"),
    UNLIKELY("Unlikely to work"),
}

/** A pre-test expectation about a popular app. None of these has been run on WinDroid. */
data class KnownApp(
    val displayName: String,
    val category: AppCategory,
    val level: CompatibilityLevel,
    val note: String,
    val memoryHeavy: Boolean,
    val filePattern: Regex,
)

object KnownApps {
    private fun app(
        name: String,
        category: AppCategory,
        level: CompatibilityLevel,
        pattern: String,
        note: String,
        memoryHeavy: Boolean = false,
    ) = KnownApp(name, category, level, note, memoryHeavy, Regex(pattern))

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
        ),
        app(
            "Android Studio", AppCategory.DEVELOPMENT, CompatibilityLevel.UNLIKELY,
            """^(android-studio|studio64|studio$)""",
            "A very large Java IDE that wants more memory than a phone can spare under emulation.",
            memoryHeavy = true,
        ),
        app(
            "IntelliJ IDEA", AppCategory.DEVELOPMENT, CompatibilityLevel.CHALLENGING,
            """^idea(iu|ic|64|-\d|$)""",
            "A large Java IDE. Expect it to be very slow under emulation.",
            memoryHeavy = true,
        ),
        app(
            "PyCharm", AppCategory.DEVELOPMENT, CompatibilityLevel.CHALLENGING,
            """^pycharm""",
            "A large Java IDE. Expect it to be very slow under emulation.",
            memoryHeavy = true,
        ),
        app(
            "Obsidian", AppCategory.PRODUCTIVITY, CompatibilityLevel.CHALLENGING,
            """^obsidian""",
            "An Electron app. Obsidian's own Android app will be much faster.",
            memoryHeavy = true,
        ),
        app(
            "OBS Studio", AppCategory.CREATIVE, CompatibilityLevel.UNLIKELY,
            """^obs(-studio|64|32|$)""",
            "Relies on Direct3D 11 and Windows capture APIs, and can't capture the Android " +
                "screen from inside Wine.",
        ),
        app(
            "Microsoft Office", AppCategory.PRODUCTIVITY, CompatibilityLevel.UNLIKELY,
            """^(officesetup|winword|excel|powerpnt)""",
            "Current Microsoft 365 installers generally fail under stock Wine. Some older " +
                "Office releases work.",
            memoryHeavy = true,
        ),
    )

    fun match(fileName: String): KnownApp? {
        val stem = fileName.substringBeforeLast('.').lowercase()
        return all.firstOrNull { it.filePattern.containsMatchIn(stem) }
    }
}
