package org.threeform.idea.plugins.skills.model

import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.schema.JsonSchema
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.io.path.invariantSeparatorsPathString

internal const val SKILL_FILE = "SKILL.md"
internal const val SKILL_ACTION_PREFIX = "Threeform.Skill."
internal const val NAME = "name"
internal const val REQUIRED = "required"
internal const val MAX_FIELDS = 32
private const val MAX_BYTES = 512 * 1024
private const val FRONTMATTER = "---"
private const val DESCRIPTION = "description"
private const val ARGUMENTS = "arguments"
private const val HINT = "argument-hint"
private const val VISIBLE = "user-invocable"
private const val ENABLED = "enabled"
private const val DIGEST = "SHA-256"
private const val BOM = '\uFEFF'

internal fun fingerprint(value: String): String =
    HexFormat.of().formatHex(MessageDigest.getInstance(DIGEST).digest(value.toByteArray()))

internal enum class Scope { PROJECT, PERSONAL, IDE, CUSTOM }

internal data class Source(val scope: Scope, val base: Path, val path: Path) {
    val label = (if (scope == Scope.PROJECT) base.relativize(path) else path).invariantSeparatorsPathString
    val actionId = SKILL_ACTION_PREFIX + fingerprint(scope.name + label)
    val isExternal get() = scope != Scope.PROJECT
}

internal data class Skill(
    val source: Source,
    val name: String,
    val description: String,
    val text: String,
    val body: String,
    val declared: List<Field>,
    val hint: String?,
) {
    val revision = fingerprint(text)
}

internal object SkillReader {
    private val yaml = LoadSettings.builder()
        .setSchema(JsonSchema())
        .setCodePointLimit(MAX_BYTES)
        .setAllowDuplicateKeys(false)
        .setAllowRecursiveKeys(false)
        .setMaxAliasesForCollections(0)
        .build()

    fun read(source: Source): Skill? {
        val bytes = Files.newInputStream(source.path).use { it.readNBytes(MAX_BYTES + 1) }
        require(bytes.size <= MAX_BYTES) { "Skill file exceeds the size limit." }
        return parse(source, bytes.decodeToString(throwOnInvalidSequence = true))
    }

    fun parse(source: Source, text: String): Skill? {
        val lines = text.trimStart(BOM).lines()
        val front = lines.first().trimEnd() == FRONTMATTER
        val end = if (front) lines.indices.firstOrNull { it > 0 && lines[it].trimEnd() == FRONTMATTER }
            ?: error("Missing closing frontmatter delimiter.") else -1
        val meta = if (front) {
            val raw = lines.subList(1, end).joinToString("\n")
            if (raw.isBlank()) emptyMap<String, Any>() else
                Load(yaml).loadFromString(raw) as? Map<*, *> ?: error("Expected a YAML mapping.")
        } else emptyMap<String, Any>()
        if (meta[VISIBLE] == false || meta[ENABLED] == false) return null
        val body = lines.drop(end + 1).joinToString("\n").trim()
        val name = (meta[NAME] as? String)?.trim()?.takeIf(String::isNotEmpty)
            ?: source.path.parent.fileName.toString()
        require(name.none(Char::isISOControl)) { "Invalid skill name." }
        val fields = when (val args = meta[ARGUMENTS]) {
            is List<*> -> args.mapNotNull { arg ->
                when (arg) {
                    is String -> Field.named(arg)
                    is Map<*, *> -> (arg[NAME] as? String)?.let { Field.named(it, arg[REQUIRED] == true) }
                    else -> null
                }
            }
            is Map<*, *> -> args.entries.mapNotNull { (key, value) ->
                (key as? String)?.let { Field.named(it, (value as? Map<*, *>)?.get(REQUIRED) == true) }
            }
            is String -> Inference.hints(args)
            else -> emptyList()
        }
        require(fields.size <= MAX_FIELDS) { "Too many declared arguments." }
        return Skill(source, name, meta[DESCRIPTION] as? String ?: "", text, body, fields, meta[HINT] as? String)
    }
}
