package org.threeform.idea.plugins.skills.catalog

import org.threeform.idea.plugins.skills.model.SKILL_FILE
import org.threeform.idea.plugins.skills.model.Scope
import org.threeform.idea.plugins.skills.model.Skill
import org.threeform.idea.plugins.skills.model.SkillReader
import org.threeform.idea.plugins.skills.model.Source
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name

internal const val SKILLS = "skills"
internal const val AGENTS = ".agents"
internal const val CLAUDE = ".claude"
internal const val CODEX = ".codex"
internal val owners = setOf(AGENTS, CLAUDE, CODEX, ".junie", ".github", ".cursor", ".gemini", ".opencode", ".windsurf", ".roo", ".pi")
private val ignored = setOf(".git", ".idea", ".gradle", ".venv", "node_modules", "build", "target", "dist", "out", ".next", ".cache", ".intellijPlatform")

internal data class Root(val base: Path, val scope: Scope, val folder: Path)
internal data class SearchSpace(
    val projects: List<Path>,
    val additional: List<Root> = emptyList(),
    val disabled: Set<Path> = emptySet(),
)
internal data class Index(
    val skills: Map<String, Skill> = emptyMap(),
    val watched: Set<Path> = emptySet(),
    val failures: Map<Path, String> = emptyMap(),
)

/** Scans once per event batch, skipping generated trees and following links only inside skill roots. */
internal class Discovery(private val space: SearchSpace, private val checkActive: () -> Unit = {}) {
    private val seenProjects = hashSetOf<Path>()
    private val seenSkills = hashSetOf<Path>()
    private val skills = linkedMapOf<String, Skill>()
    private val failures = linkedMapOf<Path, String>()
    private val watches = linkedSetOf<Path>()

    fun scan(): Index {
        space.projects.forEach { base ->
            owners.forEach { watch(base.resolve(it).resolve(SKILLS)) }
            visitProject(base, base)
        }
        space.additional.forEach { root ->
            watch(root.folder)
            if (Files.isDirectory(root.folder)) visitSkillRoot(root, root.folder)
        }
        return Index(skills, watches, failures)
    }

    private fun visitProject(base: Path, directory: Path) {
        if (!seenProjects.add(directory)) return
        children(directory) { child ->
            if (child.name in owners) {
                val folder = child.resolve(SKILLS)
                watch(folder)
                val project = space.projects.first()
                val scope = if (base.startsWith(project)) Scope.PROJECT else Scope.CUSTOM
                if (Files.isDirectory(folder)) visitSkillRoot(Root(project, scope, folder), folder)
            } else if (child.name !in ignored && !Files.isSymbolicLink(child) && Files.isDirectory(child)) {
                visitProject(base, child)
            }
        }
    }

    private fun visitSkillRoot(root: Root, directory: Path) {
        if (directory in space.disabled) return
        val actual = try { directory.toRealPath() } catch (_: IOException) { return }
        if (!seenSkills.add(actual) || actual in space.disabled) return
        watch(actual)
        val file = directory.resolve(SKILL_FILE)
        if (Files.isRegularFile(file)) {
            try {
                if (file in space.disabled || !seenSkills.add(file.toRealPath())) return
                val skill = SkillReader.read(Source(root.scope, root.base, file)) ?: return
                skills[skill.source.actionId] = skill
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                failures[file] = "Invalid or unreadable skill definition"
            }
            return
        }
        children(directory, preferPhysical = true) { child ->
            if (child.name !in ignored && Files.isDirectory(child)) visitSkillRoot(root, child)
        }
    }

    private inline fun children(directory: Path, preferPhysical: Boolean = false, visit: (Path) -> Unit) {
        checkActive()
        try {
            Files.newDirectoryStream(directory).use { stream ->
                if (preferPhysical) stream.sortedWith(compareBy(Files::isSymbolicLink, Path::toString)).forEach(visit)
                else stream.forEach(visit)
            }
        } catch (_: java.nio.file.DirectoryIteratorException) {
            failures[directory] = "Cannot list directory contents"
        } catch (_: IOException) {
            if (Files.exists(directory)) failures[directory] = "Cannot read directory"
        }
    }

    private fun watch(folder: Path) {
        generateSequence(folder) { it.parent }.firstOrNull { Files.isDirectory(it) }?.let(watches::add)
    }
}
