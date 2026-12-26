package org.threeform.idea.plugins.skills.catalog

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.SerializablePersistentStateComponent
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.options.BoundConfigurable
import com.intellij.openapi.project.ProjectManager
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.bindIntValue
import com.intellij.ui.dsl.builder.panel
import org.threeform.idea.plugins.skills.air.AirSchemaProvider
import org.threeform.idea.plugins.skills.air.DEFAULT_HISTORY_DAYS
import org.threeform.idea.plugins.skills.air.HISTORY_DAYS_RANGE

internal const val DISPLAY_NAME = "Agent Skill Actions"
private const val SETTINGS_ID = "ThreeformSkillActions"
private const val SETTINGS_FILE = "agent-skill-actions.xml"

internal data class Preferences(
    val personal: Boolean = false,
    val ide: Boolean = false,
    val additional: String = "",
    val ai: Boolean = false,
    val model: String = "",
    val historyDays: Int = DEFAULT_HISTORY_DAYS,
)

@State(name = SETTINGS_ID, storages = [Storage(SETTINGS_FILE)])
@Service(Service.Level.APP)
internal class SkillSettings : SerializablePersistentStateComponent<Preferences>(Preferences()) {
    fun save(value: Preferences) {
        updateState { value }
        ProjectManager.getInstance().openProjects.forEach { it.serviceIfCreated<SkillCatalog>()?.refresh() }
    }
}

internal class SkillConfigurable : BoundConfigurable(DISPLAY_NAME) {
    private val settings get() = ApplicationManager.getApplication().service<SkillSettings>()
    private var personal = false
    private var ide = false
    private var additional = ""
    private var ai = false
    private var model = ""
    private var historyDays = DEFAULT_HISTORY_DAYS

    override fun createPanel() = panel {
        group("Skill sources") {
            row { label("Project skills are discovered automatically, including nested packages.") }
            row { checkBox("Include personal skill directories").bindSelected(::personal) }
            row { checkBox("Include IDE-wide skills installed by Air").bindSelected(::ide) }
            row("Additional skill directories") {
                textArea().bindText(::additional)
                    .comment("One absolute directory per line. Each may contain a skill or a collection of skills.")
            }
        }
        group("Air sessions") {
            row("Session history (days)") {
                spinner(HISTORY_DAYS_RANGE).bindIntValue(::historyDays)
                    .comment("Show sessions updated within this many days. One day covers the last 24 hours.")
            }
        }
        group("Argument inference") {
            if (!AirSchemaProvider.available()) {
                row { comment("Air model access is unavailable in this IDE. Local inference remains enabled.") }
            }
            row { checkBox("Use an Air provider for ambiguous skills").bindSelected(::ai) }
            row("Model ID") {
                textField().bindText(::model)
                    .comment("Enter a model available through Air’s OpenAI or Anthropic API. Leave blank for local inference.")
            }
            row { comment("When enabled in a trusted project, only the selected skill text and field extraction instructions are sent to Air. Validated field definitions are cached locally.") }
        }
    }

    override fun reset() {
        with(settings.state) {
            this@SkillConfigurable.personal = personal
            this@SkillConfigurable.ide = ide
            this@SkillConfigurable.additional = additional
            this@SkillConfigurable.ai = ai
            this@SkillConfigurable.model = model
            this@SkillConfigurable.historyDays = historyDays.coerceIn(HISTORY_DAYS_RANGE)
        }
        super.reset()
    }

    override fun apply() {
        super.apply()
        settings.save(Preferences(personal, ide, additional, ai, model.trim(), historyDays))
    }
}
