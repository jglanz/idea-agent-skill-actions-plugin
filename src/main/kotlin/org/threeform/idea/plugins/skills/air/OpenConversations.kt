package org.threeform.idea.plugins.skills.air

import com.intellij.air.thread.view.AgentThreadViewVirtualFile
import com.intellij.air.frontend.core.sessionWorkspaceIdOrNull
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val THREAD_PROTOCOL = "agent-thread-view"

/** The session SPI can grow a public adapter ahead of Air 263 when JetBrains exposes one. */
internal fun airRouter(project: Project): AirRouter =
    AirRouter(listOf(AirIntegration(project))) { openConversations(project) }

private suspend fun openConversations(project: Project) = withContext(Dispatchers.EDT) {
    FileEditorManager.getInstance(project).allEditors.mapNotNull { editor ->
        val file = editor.file
        if (file.fileSystem.protocol != THREAD_PROTOCOL) return@mapNotNull null
        try {
            val thread = file as? AgentThreadViewVirtualFile ?: return@mapNotNull null
            if (thread.sessionWorkspaceId != project.sessionWorkspaceIdOrNull()) return@mapNotNull null
            if (thread.isPendingThread || thread.subAgentId != null) return@mapNotNull null
            val identity = thread.localSessionIdentity ?: return@mapNotNull null
            val agent = thread.agentId?.value ?: return@mapNotNull null
            Destination(
                DestinationId(agent, identity.localSessionId.value),
                agent, file.presentableName, identity.projectDirectory,
            )
        } catch (_: LinkageError) {
            // A title without a verified identity is never a valid delivery target.
            null
        }
    }.distinctBy { it.id }
}
