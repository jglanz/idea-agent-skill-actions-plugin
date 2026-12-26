package org.threeform.idea.plugins.skills.air

import com.intellij.air.shared.core.identity.LocalSessionIdentity
import com.intellij.air.shared.core.identity.SessionWorkspaceId
import com.intellij.air.shared.prompt.AgentPromptExistingSessionRequest
import com.intellij.air.shared.prompt.AgentPromptExistingThreadEntry
import com.intellij.air.shared.prompt.AgentPromptInitialMessageRequest
import com.intellij.air.shared.prompt.AgentPromptLaunchPresentation
import com.intellij.platform.project.ProjectId

/** Air changed the target parameter within the 2026.3.2 product line.
 *  The older catalog's thread ID is distinct from its local session identity.
 */
internal object ExistingSessionRequests {
    private const val THREAD_ID = "id"
    private val byIdentity = constructorFor(LocalSessionIdentity::class.java)
    private val byThread = constructorFor(String::class.java)
    private val idField = AgentPromptExistingThreadEntry::class.java.fields.firstOrNull {
        it.name == THREAD_ID && it.type == String::class.java
    }

    private fun constructorFor(target: Class<*>) = try {
        AgentPromptExistingSessionRequest::class.java.getConstructor(
            SessionWorkspaceId::class.java, String::class.java, target,
            AgentPromptInitialMessageRequest::class.java, ProjectId::class.java,
            AgentPromptLaunchPresentation::class.java,
        )
    } catch (_: NoSuchMethodException) {
        null
    }

    fun threadId(entry: AgentPromptExistingThreadEntry): String? = idField?.get(entry) as? String

    fun bind(
        workspace: SessionWorkspaceId,
        identity: LocalSessionIdentity,
        threadId: String?,
        host: ProjectId,
    ): ((AgentPromptInitialMessageRequest) -> AgentPromptExistingSessionRequest)? {
        val constructor = byIdentity ?: byThread ?: return null
        val target = if (byIdentity != null) identity else threadId?.takeIf(String::isNotBlank) ?: return null
        return { message ->
            constructor.newInstance(
                workspace, identity.projectDirectory, target, message, host, AgentPromptLaunchPresentation.OPEN_AND_FOCUS,
            )
        }
    }
}
