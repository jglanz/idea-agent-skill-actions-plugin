package org.threeform.idea.plugins.skills.model

import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

internal enum class ContextValue { DIRECTORY, FILE, FILE_NAME, PROJECT, SELECTION, LINE, NONE }

internal data class SkillContext(
    val project: Path,
    val focused: Path? = null,
    val isDirectory: Boolean = false,
    val selectedText: String? = null,
    val line: Int? = null,
) {
    private fun display(path: Path?): String? = path?.let {
        when {
            it == project -> CURRENT_DIRECTORY
            it.startsWith(project) -> project.relativize(it).invariantSeparatorsPathString
            else -> it.invariantSeparatorsPathString
        }
    }

    fun value(kind: ContextValue): String = when (kind) {
        ContextValue.DIRECTORY -> display(if (isDirectory) focused else focused?.parent)
        ContextValue.FILE -> display(focused.takeUnless { isDirectory })
        ContextValue.FILE_NAME -> focused?.fileName?.toString().takeUnless { isDirectory }
        ContextValue.PROJECT -> project.invariantSeparatorsPathString
        ContextValue.SELECTION -> selectedText
        ContextValue.LINE -> line?.toString()
        ContextValue.NONE -> null
    }.orEmpty()

    private companion object {
        const val CURRENT_DIRECTORY = "."
    }
}

internal data class Field(val name: String, val context: ContextValue = ContextValue.NONE, val required: Boolean = false) {
    companion object {
        private val separators = Regex("""[-_\s]+""")
        private val directory = setOf("dir", "folder", "directory", "targetdir", "targetdirectory", "parentdirectory", "cwd")
        private val file = setOf("file", "filepath", "currentfile", "sourcefile", "path", "selectedfile")
        private val project = setOf("project", "projectroot", "projectpath", "workspace", "repo")
        private val selection = setOf("selection", "selectedtext", "snippet", "selectedcode")
        private val line = setOf("line", "linenumber", "caretline")
        private val currentName = setOf("currentfilename", "selectedfilename", "basename")

        fun named(raw: String, required: Boolean = false): Field {
            val name = raw.trim()
            require(name.isNotBlank() && name.none(Char::isISOControl)) { "Invalid field name." }
            val kind = when (name.lowercase().replace(separators, "")) {
                in directory -> ContextValue.DIRECTORY
                in file -> ContextValue.FILE
                in project -> ContextValue.PROJECT
                in selection -> ContextValue.SELECTION
                in line -> ContextValue.LINE
                in currentName -> ContextValue.FILE_NAME
                else -> ContextValue.NONE
            }
            return Field(name, kind, required)
        }
    }
}

internal object Inference {
    const val FREE_TEXT = "Instructions"
    private const val DIRECTORY = "Target directory"
    private const val NEW_NAME = "New file name(s)"
    private const val POSITIONAL = "Argument"
    private val hintTokens = Regex("""\[([^\]]+)]|<([^>]+)>""")
    private val identifiers = Regex("""[A-Za-z][\w.-]*(?:[ ,]+[A-Za-z][\w.-]*)*""")
    private val delimiters = Regex("""[ ,]+""")
    private val positional = Regex("""(?<![\\\w$])\$(?:ARGUMENTS\[(\d+)]|(\d+))(?![\w$])""")
    private val template = Regex("""\{\{\s*([a-zA-Z][\w.-]*)\s*}}""")
    private val inputs = Regex("""^#{1,6}\s+(?:required |optional )?(?:arguments|parameters|inputs)\s*:?\s*$""", RegexOption.IGNORE_CASE)
    private val bullet = Regex("""^\s*[-*+]\s+[*\x60]{0,2}([\w -]+?)[*\x60]{0,2}(?:\s*[:–—]\s*.*)?$""")
    private val title = Regex("""^#{1,6}\s""")
    private val heading = Regex("""^#{1,6}\s+(?:\d+[.)]\s*)?(?:resolve|choose|ask for|enter|specify|determine)\s+(?:the\s+)?(.+?)\s*$""", RegexOption.IGNORE_CASE)
    private val target = Regex("""(?:target |parent |output )?(?:dir(?:ectory)?|folder|directory path)""")
    private val newFile = Regex("""(?:new )?file ?name(?:s|\(s\))?""")
    private val example = Regex("""^#{1,6}\s+.*\b(?:examples?|walkthrough|sample)\b""", RegexOption.IGNORE_CASE)
    private val fence = Regex("""^\s*(?:~~~|```)""")

    fun hints(hint: String): List<Field> {
        val tokens = hintTokens.findAll(hint).map { token ->
            val required = token.groupValues[2].isNotBlank()
            Field.named(token.groupValues[1].ifBlank { token.groupValues[2] }, required)
        }.toList()
        if (tokens.isNotEmpty()) return tokens
        return if (identifiers.matches(hint)) hint.split(delimiters).map { Field.named(it) } else emptyList()
    }

    fun fields(skill: Skill): List<Field> {
        if (skill.declared.isNotEmpty()) return skill.declared
        val hinted = skill.hint?.let(::hints).orEmpty()
        if (hinted.isNotEmpty()) return hinted.take(MAX_FIELDS)
        val lines = instructions(skill.body)
        val inputsByName = fromInputSections(lines)
        if (inputsByName.isNotEmpty()) return inputsByName
        val placeholders = lines.flatMap { line -> template.findAll(line).map { Field.named(it.groupValues[1]) } }
        if (placeholders.isNotEmpty()) return placeholders.distinct().take(MAX_FIELDS)
        val last = lines.flatMap { line -> positional.findAll(line).mapNotNull { match ->
            match.groupValues.drop(1).firstNotNullOfOrNull(String::toIntOrNull)
        } }.maxOrNull()
        if (last != null && last < MAX_FIELDS) return (0..last).map { Field("$POSITIONAL " + (it + 1)) }
        return lines.mapNotNull { line ->
            val subject = heading.matchEntire(line)?.groupValues?.get(1)?.lowercase() ?: return@mapNotNull null
            when {
                target.matches(subject) -> Field.named(DIRECTORY, required = true)
                newFile.matches(subject) -> Field(NEW_NAME, required = true)
                else -> null
            }
        }.distinct().ifEmpty { listOf(Field(FREE_TEXT)) }
    }

    private fun fromInputSections(lines: List<String>): List<Field> {
        var accepting = false
        return lines.mapNotNull { line ->
            if (title.containsMatchIn(line)) accepting = inputs.matches(line)
            if (!accepting) return@mapNotNull null
            bullet.matchEntire(line)?.groupValues?.get(1)?.trim()?.takeIf(String::isNotBlank)?.let { Field.named(it) }
        }.distinct().take(MAX_FIELDS)
    }

    private fun instructions(body: String): List<String> {
        var inFence = false
        var exampleLevel: Int? = null
        return body.lines().filter { line ->
            if (fence.containsMatchIn(line)) {
                inFence = !inFence
                false
            } else if (inFence) false else {
                val level = line.takeWhile { it == '#' }.length
                if (level > 0 && level <= (exampleLevel ?: 0)) exampleLevel = null
                if (example.containsMatchIn(line)) exampleLevel = level
                exampleLevel == null
            }
        }
    }
}
