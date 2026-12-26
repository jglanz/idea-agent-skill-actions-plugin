package org.threeform.idea.plugins.skills.air

import com.intellij.air.frontend.core.AgentCatalogResolvedState
import com.intellij.air.frontend.core.ResolvedAgentCatalog
import com.intellij.air.frontend.core.agentDisplayName
import com.intellij.air.frontend.core.sessionWorkspaceIdOrNull
import com.intellij.air.frontend.launch.AgentNewSessionMessageStart
import com.intellij.air.frontend.launch.agentNewSessionLauncher
import com.intellij.air.frontend.prompt.ui.AgentPromptBackendLaunchService
import com.intellij.air.shared.core.AgentSessionActivity
import com.intellij.air.shared.core.identity.LocalSessionId
import com.intellij.air.shared.core.identity.LocalSessionIdentity
import com.intellij.air.shared.core.thread.AgentThreadLaunchMode
import com.intellij.air.shared.prompt.AgentPromptExistingThreadsRequest
import com.intellij.air.shared.prompt.AgentPromptInitialMessageRequest
import com.intellij.air.shared.prompt.AgentPromptLaunchProfile
import com.intellij.air.shared.prompt.AgentPromptLaunchResult
import com.intellij.air.shared.prompt.AgentPromptThreadCatalogApi
import com.intellij.air.shared.session.AgentCatalogSnapshotDto
import com.intellij.air.shared.session.AgentLaunchRoute
import com.intellij.air.shared.session.installedAcpTargetOf
import com.intellij.air.shared.session.isRouteEnabled
import com.intellij.air.shared.threads.AgentEntryPoint
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.platform.project.projectId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

/** An enabled catalog listing may still require an installation. */
internal fun AgentCatalogSnapshotDto.hasInstallation(route: AgentLaunchRoute, cliAvailable: Boolean): Boolean =
    when {
        route == AgentLaunchRoute.terminal(route.agentId) -> cliAvailable
        route.runsInCloud() -> launchTargets.any { it.route == route }
        else -> installedAcpTargetOf(route.agentId) == route.targetId
    }

/** Air 263. All binary references to its internal session services stay in this adapter. */
internal class AirIntegration(private val project: Project) : AirPort {
    private fun workspace() = project.sessionWorkspaceIdOrNull() ?: throw AirUnavailable("Open a project folder to use Air.")

    private suspend fun catalog(): ResolvedAgentCatalog {
        val state = AgentCatalogResolvedState.getInstance(project).state
        return withTimeoutOrNull(CATALOG_TIMEOUT) { state.first { it.availabilityInitialized } }
            ?: throw AirUnavailable("Air is still loading agents. Refresh the list in a moment.")
    }

    private fun ResolvedAgentCatalog.configured(route: AgentLaunchRoute): Boolean =
        availability.isRouteAvailable(route) && catalog.isRouteEnabled(settings, route) &&
            catalog.hasInstallation(route, availabilityByAgentId[route.agentId] == true)

    private fun ResolvedAgentCatalog.routes(newSession: Boolean = true) = catalog.agents.mapNotNull { agent ->
        val id = agent.agentId
        if (!agent.promptLaunchable || !isAgentEnabled(id) || (newSession && !agent.offeredForNewSession)) return@mapNotNull null
        val route = availability.routesOf(id).filter { configured(it) }
            .minByOrNull { it.runsInCloud() } ?: return@mapNotNull null
        id to route
    }.toMap()

    override suspend fun agents() = catalog().routes().map { (agent, route) ->
        Destination(DestinationId(agent.value), agentDisplayName(agent), cloud = route.runsInCloud())
    }

    override suspend fun sessions(refresh: Boolean, agentId: String?): List<Destination> = coroutineScope {
        val workspace = workspace()
        val catalog = catalog()
        val api = AgentPromptThreadCatalogApi.getInstance()
        catalog.routes(newSession = false).keys.filter { agentId == null || it.value == agentId }.map { agent ->
            async {
                val request = AgentPromptExistingThreadsRequest(workspace, agent)
                val cached = if (refresh) null else api.existingThreadsSnapshot(request)
                val snapshot = cached?.takeIf { it.hasLoaded && !it.hasError && !it.isLoading }
                    ?: api.refreshExistingThreads(request)
                if (snapshot.hasError) return@async emptyList()
                snapshot.threads.mapNotNull { thread ->
                    if (thread.activity == AgentSessionActivity.DRAFT) return@mapNotNull null
                    val identity = thread.localSessionIdentity
                    Destination(
                        DestinationId(agent.value, identity.localSessionId.value),
                        agentDisplayName(agent), thread.title, identity.projectDirectory, thread.updatedAt,
                        legacyThreadId = ExistingSessionRequests.threadId(thread),
                    )
                }
            }
        }.awaitAll().flatten()
    }

    override suspend fun prepare(destination: Destination): Delivery? {
        val workspace = workspace()
        val session = destination.id.session
        if (session == null) {
            val route = catalog().routes().entries.find { it.key.value == destination.id.agent }?.value ?: return null
            if (route.runsInCloud() != destination.cloud) return null
            val directory = project.basePath ?: return null
            val profile = route.profile(destination.agentName)
            val launcher = agentNewSessionLauncher()
            return { prompt ->
                withContext(Dispatchers.EDT) {
                    launcher.startWithMessage(
                        workspace, directory, profile, project, AgentEntryPoint.PROMPT,
                        AgentNewSessionMessageStart(message = prompt, threadTitle = prompt.lineSequence().first()),
                    ).await()
                }.outcome(destination)
            }
        }
        val directory = destination.directory ?: return null
        val identity = LocalSessionIdentity(directory, LocalSessionId(session))
        val request = ExistingSessionRequests.bind(workspace, identity, destination.legacyThreadId, project.projectId())
            ?: return null
        val service = project.service<AgentPromptBackendLaunchService>()
        return { prompt ->
            val message = AgentPromptInitialMessageRequest(prompt = prompt, atMostOnce = true)
            service.promptExistingSession(request(message)).outcome(destination)
        }
    }

    private fun AgentLaunchRoute.profile(name: String) = AgentPromptLaunchProfile(
        name = name, agentId = agentId, launchMode = AgentThreadLaunchMode.DEFAULT,
        launchTargetId = targetId, interactionSurfaceId = interactionSurfaceId,
    )

    private fun AgentPromptLaunchResult.outcome(destination: Destination): Outcome {
        if (!launched) return Outcome.Rejected("Air declined this request. ${error?.name.orEmpty()}")
        val session = localSessionIdentity?.localSessionId?.value ?: destination.id.session
        return Outcome.Sent(session?.let { DestinationId(destination.id.agent, it) })
    }

    private companion object {
        val CATALOG_TIMEOUT = 12.seconds
    }
}
