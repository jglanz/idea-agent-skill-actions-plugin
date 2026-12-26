package org.threeform.idea.plugins.skills.model

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.threeform.idea.plugins.skills.catalog.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

class SkillsTest {
    @get:Rule val temp = TemporaryFolder()
    private val project get() = temp.root.toPath()
    private val source get() = Source(Scope.PROJECT, project, project.resolve(DEFINITION))
    private val context get() = SkillContext(project, project.resolve(FOCUSED), selectedText = SELECTED, line = LINE)

    private fun parse(text: String) = checkNotNull(SkillReader.parse(source, text.trimIndent()))
    private fun fields(body: String) = Inference.fields(parse(body))
    private fun index(vararg extra: Root) = Discovery(SearchSpace(listOf(project), extra.toList())).scan()
    private fun write(path: Path = source.path, text: String = PROSE): Path {
        path.parent.createDirectories()
        return Files.writeString(path, text)
    }

    @Test fun resolvesNewFileInputsWithoutTakingExamplesOrOutputs() {
        val schema = fields(PROSE)
        val editor = schema.populate(context)
        assertEquals(listOf(TARGET, ""), editor.map { it.value })
        val directory = context.copy(focused = project.resolve(TARGET), isDirectory = true)
        assertEquals(editor, schema.populate(directory))
        assertEquals(listOf("", ""), schema.populate(SkillContext(project)).map { it.value })
        assertTrue(schema.all { it.required })
    }

    @Test fun ordersExplicitParametersBeforeHintsAndBody() {
        val schema = fields("""
            ---
            arguments: [selection, {name: directory, required: true}, file, line]
            argument-hint: "[unrelated]"
            ---
            {{ignored}}
        """)
        assertEquals(listOf(SELECTED, TARGET, FOCUSED, LINE.toString()), schema.populate(context).map { it.value })
        assertTrue(schema[1].required)
        assertEquals(EDIT, schema.populate(context, mapOf(schema.first().name to EDIT)).first().value)
    }

    @Test fun handlesHintsPlaceholdersAndFreeText() {
        assertEquals(listOf(TARGET, ""), fields(HINTED).populate(context).map { it.value })
        assertEquals(FOCUSED, fields("Apply to {{file}} and {{file}}").single().let { context.value(it.context) })
        assertEquals(3, fields("Run $0 with \$ARGUMENTS[2]").size)
        assertEquals(Inference.FREE_TEXT, fields(AMBIGUOUS).single().name)
        assertEquals(Inference.FREE_TEXT, fields("Review the change").single().name)
    }

    @Test fun changedFormKeepsEditsIncludingAnIntentionallyClearedSuggestion() {
        val original = fields(HINTED)
        val edits = mapOf(original.first().name to "", original.last().name to EDIT)
        val revised = fields(EXTENDED_HINT).populate(context, edits)
        assertEquals(listOf(EDIT, "", SELECTED), revised.map { it.value })
    }

    @Test fun aSharedShortcutResolvesTheDefinitionInEachProject() {
        val left = temp.newFolder().toPath()
        val right = temp.newFolder().toPath()
        write(left.resolve(DEFINITION))
        write(right.resolve(DEFINITION), HINTED)
        fun skillAt(base: Path) = Discovery(SearchSpace(listOf(base))).scan().skills.values.single()
        val a = skillAt(left)
        val b = skillAt(right)
        assertEquals(a.source.actionId, b.source.actionId)
        assertNotEquals(a.revision, b.revision)
        assertEquals(left.resolve(DEFINITION), a.source.path)
        assertEquals(right.resolve(DEFINITION), b.source.path)
    }

    @Test fun rendersAnAgentIndependentRequestAndRejectsStaleCopies() {
        write()
        val skill = parse(PROSE)
        val reviewed = fields(PROSE).populate(context).map { if (it.value.isBlank()) it.copy(value = EDIT) else it }
        val prompt = Invocation.render(skill, project, project, reviewed)
        assertTrue(DEFINITION in prompt && TARGET in prompt && EDIT in prompt)
        assertFalse(EXAMPLE in prompt)
        assertEquals(PROSE, source.path.readText())
        val other = project.resolve(OTHER)
        assertThrows(IllegalArgumentException::class.java) { Invocation.render(skill, project, other, reviewed) }
        write(other.resolve(DEFINITION), AMBIGUOUS)
        assertThrows(IllegalArgumentException::class.java) { Invocation.render(skill, project, other, reviewed) }
        assertThrows(IllegalArgumentException::class.java) {
            Invocation.render(skill, project, project, fields(PROSE).populate(context))
        }
    }

    @Test fun discoversEditsAndDeletesWithoutChangingIds() {
        assertTrue(index().skills.isEmpty())
        val file = write()
        val original = index().skills.values.single()
        file.writeText(HINTED)
        val updated = index().skills.values.single()
        assertEquals(original.source.actionId, updated.source.actionId)
        assertNotEquals(original.revision, updated.revision)
        file.deleteExisting()
        assertTrue(index().skills.isEmpty())
    }

    @Test fun isolatesNestedDuplicateNamesMalformedYamlAndDisabledFiles() {
        write()
        val nested = project.resolve(OTHER)
        write(nested.resolve(DEFINITION))
        val malformed = write(nested.resolve(MALFORMED), INVALID)
        write(project.resolve(DISABLED), HIDDEN)
        val snapshot = index()
        assertEquals(2, snapshot.skills.size)
        assertEquals(1, snapshot.skills.values.map { it.name }.distinct().size)
        assertEquals(setOf(malformed), snapshot.failures.keys)
    }

    @Test fun includesPersonalSourcesOnlyWhenEnabled() {
        val root = project.resolve(OTHER)
        write(root.resolve(SKILL_FILE))
        val personal = Root(root, Scope.PERSONAL, root)
        assertTrue(index().skills.isEmpty())
        assertEquals(Scope.PERSONAL, index(personal).skills.values.single().source.scope)
        assertTrue(Discovery(SearchSpace(listOf(project), listOf(personal), setOf(root))).scan().skills.isEmpty())
    }

    @Test fun externalContentRootsKeepDistinctBindings() {
        val first = temp.newFolder().toPath()
        val other = temp.newFolder().toPath()
        write(first.resolve(DEFINITION))
        write(other.resolve(DEFINITION))
        val discovered = Discovery(SearchSpace(listOf(first, other))).scan()
        assertEquals(2, discovered.skills.keys.size)
    }

    @Test fun proseInputsPreserveOrderAndIgnoreOutputs() {
        val schema = fields("""
            ## Inputs
            - **Directory**: where to write
            - `selection`: optional snippet
            - name: new module name
            ## Outputs
            - barrel: path to the existing barrel
        """.trimIndent())
        assertEquals(listOf(TARGET, SELECTED, ""), schema.populate(context).map { it.value })
    }

    @Test fun linkedFoldersAndCyclesProduceOneRegistration() {
        val dir = write().parent
        val root = dir.parent
        try {
            Files.createSymbolicLink(root.resolve(ALIAS), dir)
            Files.createSymbolicLink(root.resolve(LOOP), root)
        } catch (e: java.io.IOException) {
            org.junit.Assume.assumeNoException(e)
        }
        assertEquals(1, index().skills.size)
    }

    private companion object {
        const val ALIAS = "alias"
        const val LOOP = "loop"
        const val OTHER = "other"
        const val DEFINITION = ".claude/skills/new-ts-file/SKILL.md"
        const val DISABLED = ".agents/skills/hidden/SKILL.md"
        const val MALFORMED = ".junie/skills/broken/SKILL.md"
        const val INVALID = "---\nname: [invalid\n---\nInvalid"
        const val HIDDEN = "---\nuser-invocable: false\n---\nHidden"
        const val TARGET = "lib/測試 directory"
        const val FOCUSED = "$TARGET/WindowTypes.ts"
        const val SELECTED = "some\nmultiline text"
        const val LINE = 43
        const val EDIT = "WindowGeometry"
        const val EXAMPLE = "WindowManager"
        const val HINTED = "---\nargument-hint: '[directory] <name>'\n---\nRun"
        const val EXTENDED_HINT = "---\nargument-hint: '<name> [directory] [selection]'\n---\nRun"
        const val AMBIGUOUS = "Cell \$B\$2\n## Example\n### Resolve the file name\n{{ignored}}"
        const val PROSE = """---
name: new-ts-file
description: Create a new TypeScript module.
---
## 1. Resolve the target directory
The selected file gives you its parent.
## 2. Resolve the file name
Ask for the new name.
## 3. Update index.ts
## Example
Create $EXAMPLE in another folder."""
    }
}
