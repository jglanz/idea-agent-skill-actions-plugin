package org.threeform.idea.plugins.skills.catalog

import com.intellij.aiagentextensions.skills.settings.GlobalSkillsSettings
import com.intellij.aiagentextensions.skills.data.AgentSkill
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import org.threeform.idea.plugins.skills.model.Scope
import java.nio.file.Path
import kotlin.io.path.Path

private const val HOME = "user.home"
private const val EXTENSIONS = "ai-agent-extensions"
private const val AIR_AGENTS = "agents"
private const val CONFIG = ".config"
private const val OPENCODE = "opencode"
private const val CODEX_HOME = "CODEX_HOME"
private const val CLAUDE_HOME = "CLAUDE_CONFIG_DIR"
private const val PROJECT_SETTINGS = "com.intellij.aiagentextensions.skills.settings.ProjectSkillsSettings"
private const val GET_DIRECTORIES = "getAdditionalSkillDirectories"

// Air keeps this service Kotlin-internal. Limit the version-sensitive lookup to this optional source.
private fun Project.airDirectories(): List<AgentSkill> = try {
    val type = Class.forName(PROJECT_SETTINGS, false, GlobalSkillsSettings::class.java.classLoader)
    val directories = getService(type)?.let { type.getMethod(GET_DIRECTORIES).invoke(it) }
    (directories as? List<*>)?.filterIsInstance<AgentSkill>().orEmpty()
} catch (_: ReflectiveOperationException) {
    emptyList()
}

internal fun searchSpace(project: Project, bases: List<Path>, preferences: Preferences): SearchSpace {
    val roots = mutableListOf<Root>()
    val disabled = mutableSetOf<Path>()
    fun add(path: Path, scope: Scope) {
        val folder = path.normalize()
        roots += Root(folder, scope, folder)
    }
    fun custom(lines: List<String>, enabled: List<Boolean> = emptyList()) {
        lines.forEachIndexed { index, raw ->
            val path = runCatching { Path(raw.trim()) }.getOrNull()?.takeIf { it.isAbsolute } ?: return@forEachIndexed
            if (enabled.getOrNull(index) == false) disabled.add(path.normalize()) else add(path, Scope.CUSTOM)
        }
    }
    try {
        val global = service<GlobalSkillsSettings>().state
        project.airDirectories().forEach { skill ->
            val folder = skill.localDirectoryPath ?: return@forEach
            if (skill.isEnabled) add(folder, Scope.CUSTOM) else disabled.add(folder.normalize())
        }
        if (preferences.personal) custom(global.additionalSkillDirectoryPaths, global.additionalSkillDirectoryEnabled)
        if (preferences.ide && global.ideSkillDirectoryEnabled) {
            add(Path(PathManager.getSystemPath(), EXTENSIONS, AIR_AGENTS, AGENTS, SKILLS), Scope.IDE)
        }
    } catch (_: LinkageError) {
        // Older Air builds may not expose their additional directories.
    }
    custom(preferences.additional.lines())
    if (preferences.personal) {
        val home = Path(System.getProperty(HOME))
        owners.forEach { add(home.resolve(it).resolve(SKILLS), Scope.PERSONAL) }
        add(home.resolve(CONFIG).resolve(OPENCODE).resolve(SKILLS), Scope.PERSONAL)
        listOf(CODEX_HOME, CLAUDE_HOME).mapNotNull(System::getenv).forEach {
            add(Path(it).resolve(SKILLS), Scope.PERSONAL)
        }
    }
    return SearchSpace(bases, roots.distinct(), disabled)
}
