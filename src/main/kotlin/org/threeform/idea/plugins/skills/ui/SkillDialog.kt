package org.threeform.idea.plugins.skills.ui

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.ScreenUtil
import com.intellij.ui.dsl.listCellRenderer.listCellRenderer
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.*
import org.threeform.idea.plugins.skills.air.*
import org.threeform.idea.plugins.skills.catalog.SkillCatalog
import org.threeform.idea.plugins.skills.catalog.SkillSettings
import org.threeform.idea.plugins.skills.model.*
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.nio.file.Path
import javax.swing.*
import javax.swing.text.JTextComponent
import kotlin.math.roundToInt

private const val LAST_AGENT = "threeform.skills.lastAgent"
private const val LAST_SESSION = "threeform.skills.lastSession"
private val FIELD_COLUMNS = 26..56
private const val ROWS = 4
private const val PICKER_WIDTH = 270
private const val MIN_WIDTH = 460
private const val PATH_LENGTH = 62
private const val PATH_TAIL = 38
private const val TITLE_LENGTH = 48
private const val AGENT_TAIL = 12
private const val MAX_HEIGHT = 400
private const val GAP = 8
private const val MAX_SCHEMAS = 128

internal object FormSizing {
    private const val PREFERRED_FRACTION = 0.5
    private const val MAX_FRACTION = 2.0 / 3.0

    fun limit(screen: Int) = (screen * MAX_FRACTION).toInt()

    fun width(content: Int, screen: Int, minimum: Int): Int {
        val preferred = (screen * PREFERRED_FRACTION).toInt()
        return content.coerceAtMost(preferred).coerceAtLeast(minimum).coerceAtMost(limit(screen))
    }
}

internal fun fieldInput(value: String, multiline: Boolean): JTextComponent {
    val columns = value.length.coerceIn(FIELD_COLUMNS)
    return if (multiline) JBTextArea(value, ROWS, columns).apply {
        lineWrap = true
        wrapStyleWord = true
    } else JBTextField(value, columns).apply {
        // AWT reports a horizontal trackpad gesture as a shifted wheel event.
        var fraction = 0.0
        addMouseWheelListener { event ->
            if (event.isConsumed) return@addMouseWheelListener
            if (event.isShiftDown) {
                val pixels = fraction + event.preciseWheelRotation * event.scrollAmount * getFontMetrics(font).charWidth('m')
                val delta = pixels.roundToInt()
                fraction = pixels - delta
                scrollOffset += delta
                event.consume()
            } else {
                val pane = SwingUtilities.getAncestorOfClass(JScrollPane::class.java, this) ?: return@addMouseWheelListener
                pane.dispatchEvent(SwingUtilities.convertMouseEvent(this, event, pane))
            }
        }
    }
}

internal fun verticalScroll(view: JComponent? = null) = JBScrollPane().apply {
    horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    if (view != null) setViewportView(view)
}

internal fun openSkill(event: AnActionEvent, skill: Skill) {
    val project = event.project ?: return
    val base = project.basePath?.let(Path::of) ?: return
    val file = event.getData(CommonDataKeys.VIRTUAL_FILE)
    val editor = event.getData(CommonDataKeys.EDITOR)?.takeIf { file == null || it.virtualFile == file }
    val focused = file ?: editor?.virtualFile
    val context = SkillContext(
        project = base,
        focused = focused?.takeIf { it.isInLocalFileSystem }?.toNioPath(),
        isDirectory = focused?.isDirectory == true,
        selectedText = editor?.selectionModel?.selectedText,
        line = editor?.caretModel?.logicalPosition?.line?.plus(1),
    )
    SkillDialog(project, skill, context).show()
}

@Service(Service.Level.PROJECT)
internal class DialogSession(val scope: CoroutineScope) {
    val schemas = linkedMapOf<String, List<Field>>()

    fun cache(key: String, fields: List<Field>) {
        if (schemas.size >= MAX_SCHEMAS) schemas.remove(schemas.keys.first())
        schemas[key] = fields
    }
}

private class SkillDialog(
    private val project: Project,
    private var skill: Skill,
    private val context: SkillContext,
) : DialogWrapper(project, true, IdeModalityType.MODELESS) {
    private val session = project.service<DialogSession>()
    private val properties = PropertiesComponent.getInstance(project)
    // Different IDEs can share workspace.xml while keeping separate Air catalogs.
    private val product = ApplicationInfo.getInstance().build.productCode
    private val router = airRouter(project)
    private val targets = ComboBox<Destination>()
    private val refresh = JButton("Refresh")
    private val status = JBLabel()
    private val arguments = verticalScroll().apply { border = null }
    private val inputs = mutableListOf<Pair<Field, JTextComponent>>()
    private val lifecycle = SupervisorJob(session.scope.coroutineContext[Job])
    private var sending = false
    private var inference: Job? = null
    private var lookup: Job? = null
    private var loading = true
    private var uncertain = false

    init {
        title = "Run " + skill.name
        setOKButtonText("Run")
        targets.setMinimumAndPreferredWidth(JBUI.scale(PICKER_WIDTH))
        targets.renderer = listCellRenderer<Destination?> {
            text(value?.let { StringUtil.shortenTextWithEllipsis(it.label, TITLE_LENGTH, AGENT_TAIL) + suffix(it) }.orEmpty())
        }
        targets.addActionListener {
            targets.toolTipText = selected?.label
            updateButtons()
        }
        refresh.addActionListener { loadTargets(forceRefresh = true) }
        showFields(Inference.fields(skill))
        init()
        window?.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) {
                val dialog = e.component
                val limit = FormSizing.limit(ScreenUtil.getScreenRectangle(dialog).width)
                if (dialog.width > limit) dialog.setSize(limit, dialog.height)
            }
        })
        Disposer.register(disposable) { lifecycle.cancel() }
        updateButtons()
        SwingUtilities.invokeLater {
            if (lifecycle.isActive) {
                fitForm()
                loadTargets()
                infer()
            }
        }
    }

    private fun fitForm() {
        val dialog = window ?: return
        val screen = ScreenUtil.getScreenRectangle(owner ?: dialog)
        val preferred = dialog.preferredSize
        val width = FormSizing.width(preferred.width, screen.width, JBUI.scale(MIN_WIDTH))
        dialog.minimumSize = Dimension(minOf(width, JBUI.scale(MIN_WIDTH)), dialog.minimumSize.height)
        dialog.maximumSize = Dimension(FormSizing.limit(screen.width), screen.height)
        dialog.setSize(width, minOf(preferred.height, screen.height))
        dialog.setLocationRelativeTo(owner)
    }

    private fun suffix(target: Destination): String {
        val id = target.id.session ?: return ""
        return "  ·  " + id.takeLast(ID_LENGTH)
    }

    private fun launch(block: suspend CoroutineScope.() -> Unit) = session.scope.launch(
        lifecycle + Dispatchers.EDT + ModalityState.current().asContextElement(), block = block,
    )

    override fun createCenterPanel(): JComponent {
        return panel {
            row {
                val path = skill.source.label
                comment(StringUtil.shortenTextWithEllipsis(path, PATH_LENGTH, PATH_TAIL).escapeHtml()).applyToComponent {
                    toolTipText = path
                }
            }
            row { cell(arguments).align(AlignX.FILL).resizableColumn() }
            row("Air session") {
                cell(targets).align(AlignX.FILL).resizableColumn()
                cell(refresh)
            }
            row { cell(status) }
        }
    }

    private fun String.escapeHtml() = com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(this)

    override fun getPreferredFocusedComponent(): JComponent =
        inputs.firstOrNull { it.second.text.isBlank() }?.second ?: inputs.firstOrNull()?.second ?: targets

    private fun showFields(fields: List<Field>) {
        val edits = inputs.associate { it.first.name to it.second.text }
        inputs.clear()
        val form = panel {
            for ((field, value) in fields.populate(context, edits)) {
                val multiline = field.context == ContextValue.SELECTION || field.name == Inference.FREE_TEXT || '\n' in value
                val input = fieldInput(value, multiline)
                input.accessibleContext.accessibleName = field.name
                inputs += field to input
                row(field.name.escapeHtml() + if (field.required) " *" else "") {
                    cell(if (multiline) verticalScroll(input) else input).align(AlignX.FILL).resizableColumn()
                }
            }
        }
        val natural = form.preferredSize
        arguments.preferredSize = Dimension(natural.width, minOf(natural.height + JBUI.scale(GAP), JBUI.scale(MAX_HEIGHT)))
        // Only the editor scrolls horizontally, even when the inferred path is very long.
        val content = JPanel(BorderLayout()).apply {
            add(form, BorderLayout.NORTH)
            preferredSize = Dimension(0, natural.height)
        }
        arguments.setViewportView(content)
        if (arguments.isShowing) fitForm()
    }

    private fun remember(id: DestinationId?) {
        properties.setValue("$LAST_AGENT.$product", id?.agent)
        properties.setValue("$LAST_SESSION.$product", id?.session)
    }

    private fun previous(): DestinationId? {
        val agent = properties.getValue("$LAST_AGENT.$product") ?: return null
        return DestinationId(agent, properties.getValue("$LAST_SESSION.$product") ?: return null)
    }

    private val selected get() = targets.selectedItem as? Destination

    private fun updateButtons() {
        isOKActionEnabled = !loading && !sending && !uncertain && selected != null
        cancelAction.isEnabled = !sending
        refresh.isEnabled = !loading && !sending
        targets.isEnabled = !loading && !sending
        inputs.forEach { it.second.isEditable = !sending }
    }

    private fun loadTargets(forceRefresh: Boolean = false) {
        val desired = selected?.id
        loading = true
        status.text = "Loading Air sessions…"
        updateButtons()
        lookup?.cancel()
        lookup = launch {
            try {
                val historyDays = service<SkillSettings>().state.historyDays
                val choices = withTimeoutOrNull(LOOKUP_TIMEOUT) {
                    withContext(Dispatchers.IO) { router.choices(forceRefresh, historyDays) }
                }
                    ?: throw AirUnavailable("Air took too long to respond. Try Refresh.")
                targets.model = DefaultComboBoxModel(choices.entries.toTypedArray())
                targets.selectedItem = if (desired == null) choices.preferred(previous())
                    else choices.entries.singleOrNull { it.id == desired }
                status.text = when {
                    desired != null && selected == null -> "The previous destination is unavailable. Choose another session."
                    choices.notice != null -> choices.notice
                    selected == null -> "Configure a coding agent in Air, then refresh."
                    else -> ""
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                targets.removeAllItems()
                status.text = (failure as? AirUnavailable)?.message ?: "Air is unavailable. Check Air settings and refresh."
            } finally {
                loading = false
                updateButtons()
            }
        }
    }

    private fun infer() {
        val config = service<SkillSettings>().state
        if (!config.ai || config.model.isBlank() || !TrustedProjects.isProjectTrusted(project)) return
        if (inputs.singleOrNull()?.first?.name != Inference.FREE_TEXT) return
        val revision = skill.revision
        val key = fingerprint(revision + config.model)
        inference = launch {
            try {
                val fields = session.schemas[key] ?: withContext(Dispatchers.IO) {
                    AirSchemaProvider.infer(config.model, skill.text)
                }.also { session.cache(key, it) }
                if (service<SkillSettings>().state == config && skill.revision == revision &&
                    !sending && inputs.all { it.second.text.isEmpty() }) showFields(fields)
            } catch (_: TimeoutCancellationException) {
                setErrorText("Air inference timed out. Local fields are available.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                setErrorText("Air inference was unavailable. Local fields are available.")
            } catch (_: LinkageError) {
                setErrorText("This Air version has no compatible inference provider.")
            }
        }
    }

    override fun doCancelAction() {
        if (!sending) super.doCancelAction()
    }

    override fun doOKAction() {
        val target = selected ?: return
        if (sending || loading || uncertain) return
        if (!TrustedProjects.isProjectTrusted(project)) {
            setErrorText("Trust this project before running skills.")
            return
        }
        val reviewed = inputs.map { (field, input) -> Argument(field, input.text) }
        val missing = reviewed.firstOrNull { it.field.required && it.value.isBlank() }
        if (missing != null) {
            setErrorText("Enter a value for " + missing.field.name)
            return
        }
        sending = true
        inference?.cancel()
        updateButtons()
        setErrorText(null)
        status.text = "Checking the skill and session…"
        launch {
            try {
                val current = withContext(Dispatchers.IO) { SkillReader.read(skill.source) }
                val catalog = project.service<SkillCatalog>()
                if (current == null || catalog.index.skills[skill.source.actionId] == null) {
                    setErrorText("This skill is no longer enabled.")
                    return@launch
                }
                if (skill.revision != current.revision) {
                    skill = current
                    showFields(Inference.fields(current))
                    setErrorText("The skill changed. Review its updated fields before running.")
                    return@launch
                }
                val outcome = withContext(Dispatchers.IO) {
                    val workspace = target.directory?.let(Path::of) ?: context.project
                    val prompt = Invocation.render(current, context.project, workspace, reviewed)
                    router.submit(target, prompt)
                }
                when (outcome) {
                    is Outcome.Sent -> {
                        remember(outcome.id)
                        close(OK_EXIT_CODE)
                    }
                    is Outcome.Rejected -> setErrorText(outcome.message)
                    Outcome.Uncertain -> {
                        uncertain = true
                        setErrorText("Delivery could not be confirmed. Check Air before invoking this skill again.")
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (badInput: IllegalArgumentException) {
                setErrorText(badInput.message ?: "The reviewed input is invalid.")
            } catch (_: Exception) {
                setErrorText("Unable to verify the skill or session. Check the file and refresh Air.")
            } finally {
                sending = false
                if (lifecycle.isActive) {
                    status.text = ""
                    updateButtons()
                }
            }
        }
    }

    private companion object {
        const val ID_LENGTH = 8
    }
}
