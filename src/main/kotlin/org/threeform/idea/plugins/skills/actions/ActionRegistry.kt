package org.threeform.idea.plugins.skills.actions

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.*
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import org.threeform.idea.plugins.skills.catalog.SkillCatalog
import org.threeform.idea.plugins.skills.model.Skill
import org.threeform.idea.plugins.skills.ui.openSkill

private const val PLUGIN_ID = "org.threeform.idea.plugins.skillActions"

/** The action manager is global. Registered actions hold only a logical ID, never an editor or project. */
@Service(Service.Level.APP)
internal class ActionRegistry : Disposable {
    private val projects = mutableMapOf<Project, Map<String, Skill>>()
    private val active = mutableSetOf<String>()

    @Synchronized
    fun ids(): List<String> = active.toList()

    @Synchronized
    fun update(project: Project, skills: Map<String, Skill>) {
        if (skills.isEmpty()) projects.remove(project) else projects[project] = skills
        val manager = ActionManager.getInstance()
        val all = projects.values.flatMap { it.entries }.associate { it.toPair() }
        (active - all.keys).forEach {
            manager.unregisterAction(it)
            active.remove(it)
        }
        val counts = all.values.groupingBy { it.name }.eachCount()
        all.forEach { (id, skill) ->
            val label = skill.label(counts.getValue(skill.name) > 1)
            if (id !in active) {
                manager.registerAction(id, SkillAction(id, label), PluginId.getId(PLUGIN_ID))
                active.add(id)
            } else {
                manager.getAction(id)?.templatePresentation?.setText(label, false)
            }
        }
    }

    override fun dispose() {
        active.forEach { ActionManager.getInstance().unregisterAction(it) }
        active.clear()
        projects.clear()
    }
}

private fun Skill.label(ambiguous: Boolean) = if (ambiguous) "$name  ·  " + source.label else name

private fun AnActionEvent.catalog() = project?.serviceIfCreated<SkillCatalog>()?.index?.skills.orEmpty()

private class SkillAction(private val id: String, label: String) : DumbAwareAction(label) {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val skills = e.catalog()
        val skill = skills[id]
        e.presentation.isEnabledAndVisible = skill != null
        if (skill != null) {
            e.presentation.setText(skill.label(skills.values.any { it.name == skill.name && it !== skill }), false)
            e.presentation.description = skill.description
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        e.catalog()[id]?.let { openSkill(e, it) }
    }
}

internal class SkillGroup : ActionGroup(), DumbAware {
    override fun getActionUpdateThread() = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.catalog().isNotEmpty()
    }

    override fun getChildren(e: AnActionEvent?): Array<AnAction> {
        val manager = ActionManager.getInstance()
        if (e == null) return service<ActionRegistry>().ids().mapNotNull(manager::getAction).toTypedArray()
        return e.catalog().values.sortedBy { it.name.lowercase() }
            .mapNotNull { manager.getAction(it.source.actionId) }.toTypedArray()
    }
}
