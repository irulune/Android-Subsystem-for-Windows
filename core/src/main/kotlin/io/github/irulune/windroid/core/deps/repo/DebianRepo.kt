package io.github.irulune.windroid.core.deps.repo

import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One file listed in a Release file's hash section. */
data class ReleaseEntry(val path: String, val size: Long, val sha256: String)

/** The signed `Release`/`InRelease` file of a Debian-style repository. */
class ReleaseInfo(
    val fields: Map<String, String>,
    val date: Instant?,
    val validUntil: Instant?,
    val architectures: List<String>,
    val components: List<String>,
    private val sha256: Map<String, ReleaseEntry>,
) {
    fun entry(path: String): ReleaseEntry? = sha256[path]

    companion object {
        fun parse(text: String): ReleaseInfo {
            val fields = LinkedHashMap<String, String>()
            val sha256 = LinkedHashMap<String, ReleaseEntry>()
            var section: String? = null
            for (line in text.replace("\r\n", "\n").split('\n')) {
                if (line.isBlank()) continue
                if (line[0] == ' ' || line[0] == '\t') {
                    if (section == "SHA256") {
                        val parts = line.trim().split(Regex("\\s+"))
                        val size = parts.getOrNull(1)?.toLongOrNull()
                        if (parts.size == 3 && size != null && parts[0].length == 64) {
                            sha256[parts[2]] = ReleaseEntry(parts[2], size, parts[0].lowercase())
                        }
                    }
                    continue
                }
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val key = line.substring(0, colon)
                fields[key] = line.substring(colon + 1).trim()
                section = key
            }
            return ReleaseInfo(
                fields = fields,
                date = fields["Date"]?.let(::parseDate),
                validUntil = fields["Valid-Until"]?.let(::parseDate),
                architectures = fields["Architectures"]?.split(' ')?.filter { it.isNotBlank() }.orEmpty(),
                components = fields["Components"]?.split(' ')?.filter { it.isNotBlank() }.orEmpty(),
                sha256 = sha256,
            )
        }

        private val zoneNamePattern = DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss z", Locale.US)
        private val offsetPattern = DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss Z", Locale.US)

        fun parseDate(text: String): Instant? {
            val value = text.trim()
            for (pattern in listOf(zoneNamePattern, offsetPattern)) {
                try {
                    return ZonedDateTime.parse(value, pattern).withZoneSameInstant(ZoneOffset.UTC).toInstant()
                } catch (e: java.time.format.DateTimeParseException) {
                    // try the next form
                }
            }
            return null
        }
    }
}

/** One alternative inside a dependency group, such as `libllvm (<< 22)`. */
data class DebDependency(val name: String, val operator: String? = null, val version: String? = null)

/** A package from a `Packages` index. */
data class DebPackage(
    val name: String,
    val version: String,
    val architecture: String,
    /** Each inner list is a group of alternatives (`a | b`); every group must be satisfied. */
    val depends: List<List<DebDependency>>,
    val provides: List<String>,
    val filename: String,
    val size: Long,
    val sha256: String,
    val installedSizeBytes: Long,
    val homepage: String?,
    val license: String?,
    val description: String?,
)

object DependencyParser {
    private val atom = Regex("""^\s*([A-Za-z0-9][A-Za-z0-9+.\-_]*)(?::[a-z0-9]+)?\s*(?:\(\s*(<<|<=|=|>=|>>|<|>)\s*([^)\s]+)\s*\))?\s*$""")

    /** Parses a `Depends` value. Alternatives that cannot be read are dropped, never guessed. */
    fun parse(field: String?): List<List<DebDependency>> {
        if (field.isNullOrBlank()) return emptyList()
        val groups = ArrayList<List<DebDependency>>()
        for (group in field.split(',')) {
            val alternatives = group.split('|').mapNotNull { part ->
                atom.matchEntire(part)?.let { m ->
                    DebDependency(m.groupValues[1], m.groupValues[2].ifEmpty { null }, m.groupValues[3].ifEmpty { null })
                }
            }
            if (alternatives.isNotEmpty()) groups.add(alternatives)
        }
        return groups
    }

    fun parseProvides(field: String?): List<String> =
        field.orEmpty().split(',').mapNotNull { atom.matchEntire(it)?.groupValues?.get(1) }
}

object PackagesParser {
    fun parse(text: String): List<DebPackage> {
        val packages = ArrayList<DebPackage>()
        val fields = HashMap<String, String>()
        var last: String? = null

        fun flush() {
            if (fields.isNotEmpty()) toPackage(fields)?.let(packages::add)
            fields.clear()
            last = null
        }

        for (line in text.replace("\r\n", "\n").split('\n')) {
            if (line.isBlank()) {
                flush()
            } else if (line[0] == ' ' || line[0] == '\t') {
                last?.let { fields[it] = fields[it] + "\n" + line.trim() }
            } else {
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon)
                    fields[key] = line.substring(colon + 1).trim()
                    last = key
                }
            }
        }
        flush()
        return packages
    }

    private fun toPackage(f: Map<String, String>): DebPackage? {
        val name = f["Package"] ?: return null
        val sha = f["SHA256"]?.lowercase() ?: return null
        val filename = f["Filename"] ?: return null
        val size = f["Size"]?.toLongOrNull() ?: return null
        if (sha.length != 64) return null
        return DebPackage(
            name = name,
            version = f["Version"] ?: return null,
            architecture = f["Architecture"] ?: return null,
            depends = DependencyParser.parse(listOfNotNull(f["Pre-Depends"], f["Depends"]).joinToString(", ")),
            provides = DependencyParser.parseProvides(f["Provides"]),
            filename = filename,
            size = size,
            sha256 = sha,
            installedSizeBytes = (f["Installed-Size"]?.toLongOrNull() ?: 0L) * 1024L,
            homepage = f["Homepage"],
            license = f["License"],
            description = f["Description"]?.lineSequence()?.firstOrNull(),
        )
    }
}
