package org.threeform.idea.plugins.skills.air

import com.intellij.air.shared.core.thread.AgentId
import com.intellij.air.shared.core.thread.AgentThreadInteractionSurfaces
import com.intellij.air.shared.core.thread.AgentThreadLaunchMode
import com.intellij.air.shared.core.thread.acpAgentLaunchTargetId
import com.intellij.air.shared.session.AgentCatalogLaunchTargetDto
import com.intellij.air.shared.session.AgentCatalogSnapshotDto
import com.intellij.air.shared.session.AgentLaunchRoute
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.components.service
import com.intellij.openapi.extensions.PluginId
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.UIUtil
import org.threeform.idea.plugins.skills.catalog.SkillCatalog
import org.threeform.idea.plugins.skills.catalog.SkillConfigurable
import org.threeform.idea.plugins.skills.catalog.SkillSettings
import org.threeform.idea.plugins.skills.model.SKILL_FILE
import org.threeform.idea.plugins.skills.ui.fieldInput
import org.threeform.idea.plugins.skills.ui.verticalScroll
import java.awt.event.InputEvent
import java.awt.event.MouseWheelEvent
import java.nio.file.Files
import kotlin.io.path.*
import javax.swing.JSpinner
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.ScrollPaneConstants

class AirPlatformTest : BasePlatformTestCase() {
    fun testAgentMustHaveAnInstalledSourceEvenWhenOfferedByDefault() {
        val id = AgentId.from(AGENT)
        val target = AgentCatalogLaunchTargetDto(
            AGENT, AGENT, id, acpAgentLaunchTargetId(REGISTRY_ID),
            AgentThreadInteractionSurfaces.NATIVE, AgentThreadLaunchMode.DEFAULT, false,
        )
        val offered = AgentCatalogSnapshotDto(emptyList(), emptyList(), setOf(id))
        val installed = AgentCatalogSnapshotDto(emptyList(), listOf(target), setOf(id))
        assertFalse(offered.hasInstallation(target.route, cliAvailable = true))
        assertTrue(installed.hasInstallation(target.route, cliAvailable = false))
        val terminal = AgentLaunchRoute.terminal(id)
        assertFalse(installed.hasInstallation(terminal, cliAvailable = false))
        assertTrue(offered.hasInstallation(terminal, cliAvailable = true))
    }

    fun testLongPathsScrollWithoutExpandingOrDroppingText() {
        val path = SEGMENT.repeat(SEGMENTS)
        val input = fieldInput(path, multiline = false) as JTextField
        assertTrue(input.preferredSize.width < input.getFontMetrics(input.font).stringWidth(path))
        input.setSize(input.preferredSize)
        input.doLayout()
        input.caretPosition = path.length
        assertEquals(path, input.text)
        assertTrue(input.isEditable)
    }

    fun testTrackpadGesturePansLongTextWithoutChangingTheCaret() {
        val input = fieldInput(SEGMENT.repeat(SEGMENTS), multiline = false) as JTextField
        input.horizontalVisibility.setRangeProperties(0, FIELD_EXTENT, 0, TEXT_EXTENT, false)
        val caret = input.caretPosition
        fun pan(rotation: Double) {
            input.dispatchEvent(MouseWheelEvent(
                input, MouseWheelEvent.MOUSE_WHEEL, System.currentTimeMillis(), InputEvent.SHIFT_DOWN_MASK,
                0, 0, 0, 0, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, SCROLL_UNITS, 0, rotation,
            ))
        }
        pan(PARTIAL_TICK)
        assertTrue(input.scrollOffset > 0)
        pan(-PARTIAL_TICK)
        assertEquals(0, input.scrollOffset)
        assertEquals(caret, input.caretPosition)
    }

    fun testBothScrollPanesForbidHorizontalBarsAndLongLinesWrap() {
        val content = SEGMENT.repeat(SEGMENTS)
        val area = fieldInput(content, multiline = true) as JTextArea
        assertTrue(area.lineWrap)
        val inner = verticalScroll(area)
        val outer = verticalScroll()
        for (pane in listOf(inner, outer)) {
            assertEquals(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER, pane.horizontalScrollBarPolicy)
        }
        assertEquals(content, area.text)
    }

    fun testHistorySettingAppliesAndResets() {
        val settings = service<SkillSettings>()
        val previous = settings.state
        val configurable = SkillConfigurable()
        try {
            val root = checkNotNull(configurable.createComponent())
            configurable.reset()
            val days = checkNotNull(UIUtil.findComponentOfType(root, JSpinner::class.java))
            assertEquals(DEFAULT_HISTORY_DAYS, days.value)
            days.value = WEEK
            assertTrue(configurable.isModified)
            configurable.apply()
            assertEquals(WEEK, settings.state.historyDays)
            days.value = DEFAULT_HISTORY_DAYS
            configurable.reset()
            assertEquals(WEEK, days.value)
        } finally {
            settings.save(previous)
            configurable.disposeUIResources()
        }
    }

    fun testAirDependencyAndProject() {
        assertTrue("Air must load in the sandbox", PluginManagerCore.isPluginInstalled(PluginId.getId(AIR_PLUGIN_ID)))
        assertNotNull(airRouter(project))
    }

    fun testSettingsPaneOpensWithPersonalSkillsDisabled() {
        val configurable = SkillConfigurable()
        try {
            assertNotNull(configurable.createComponent())
            configurable.reset()
            assertFalse(configurable.isModified)
            assertFalse(service<SkillSettings>().state.personal)
        } finally {
            configurable.disposeUIResources()
        }
    }

    fun testFileWatcherAndActionRegistration() {
        val catalog = project.service<SkillCatalog>()
        val settings = service<SkillSettings>()
        val previous = settings.state
        val root = Files.createTempDirectory(TEMP_PREFIX)
        val file = root.resolve(SUBDIRECTORY).resolve(SKILL_FILE)
        val actions = ActionManager.getInstance()
        try {
            settings.save(previous.copy(additional = root.toString()))
            await("register directory") { root in catalog.index.watched }
            file.parent.createDirectories()
            file.writeText(INITIAL)
            await("discover external creation") { catalog.index.skills.values.any { it.source.path == file } }
            val id = catalog.index.skills.values.single { it.source.path == file }.source.actionId
            val action = checkNotNull(actions.getAction(id))
            file.writeText(EDITED)
            await("refresh changed label") { catalog.index.skills[id]?.name == NEW_NAME }
            assertSame(action, actions.getAction(id))
            assertEquals(NEW_NAME, action.templatePresentation.text)
            val moved = root.resolve(MOVED)
            file.parent.moveTo(moved)
            val renamed = moved.resolve(SKILL_FILE)
            await("follow an external folder rename") {
                actions.getAction(id) == null && catalog.index.skills.values.any { it.source.path == renamed }
            }
            val renamedId = catalog.index.skills.values.single { it.source.path == renamed }.source.actionId
            assertNotNull(actions.getAction(renamedId))
            renamed.deleteExisting()
            await("unregister missing skill") { actions.getAction(renamedId) == null }
            settings.save(previous)
            await("stop watching disabled root") { root !in catalog.index.watched }
        } finally {
            settings.save(previous)
            root.toFile().deleteRecursively()
        }
    }

    private fun await(description: String, ready: () -> Boolean) =
        PlatformTestUtil.waitWithEventsDispatching(description, ready, TIMEOUT_SECONDS)

    private companion object {
        const val AGENT = "sample"
        const val REGISTRY_ID = "acp.registry.sample"
        const val SEGMENT = "directory/"
        const val SEGMENTS = 150
        const val PARTIAL_TICK = 0.5
        const val SCROLL_UNITS = 3
        const val FIELD_EXTENT = 100
        const val TEXT_EXTENT = 800
        const val WEEK = 7
        const val AIR_PLUGIN_ID = "com.intellij.air"
        const val TIMEOUT_SECONDS = 15
        const val TEMP_PREFIX = "skill-action-test"
        const val SUBDIRECTORY = "test-skill"
        const val MOVED = "moved-skill"
        const val INITIAL = "---\nname: sample\n---\nDo work."
        const val NEW_NAME = "different"
        const val EDITED = "---\nname: $NEW_NAME\n---\nDo different work."
    }
}
