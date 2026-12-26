package org.threeform.idea.plugins.skills.catalog

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.threeform.idea.plugins.skills.actions.ActionRegistry
import org.threeform.idea.plugins.skills.model.SKILL_FILE
import java.io.IOException
import java.nio.file.FileSystems
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds.*
import java.nio.file.WatchKey
import java.nio.file.WatchService
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

internal class CatalogStartup : ProjectActivity {
    override suspend fun execute(project: Project) {
        project.service<SkillCatalog>()
    }
}

@Service(Service.Level.PROJECT)
internal class SkillCatalog(private val project: Project, scope: CoroutineScope) : Disposable {
    private val changes = Channel<Unit>(Channel.CONFLATED)
    @Volatile var index = Index()
        private set

    init {
        project.messageBus.connect(this).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                if (events.any { event ->
                    val name = event.path.substringAfterLast('/')
                    name == SKILL_FILE || name == SKILLS || name in owners
                }) refresh()
            }
        })
        scope.launch(Dispatchers.IO) {
            val watches = runCatching { FileSystems.getDefault().newWatchService() }.getOrNull()
            val keys = mutableMapOf<Path, WatchKey>()
            val listener = watches?.let { launch { listen(it) } }
            try {
                while (isActive) {
                    try {
                        val space = searchSpace(project, bases(), service<SkillSettings>().state)
                        val next = Discovery(space) { ensureActive() }.scan()
                        if (watches != null) reconcile(watches, keys, next.watched)
                        withContext(Dispatchers.EDT) {
                            if (!project.isDisposed && next != index) {
                                (next.failures - index.failures.keys).forEach { (path, reason) ->
                                    logger<SkillCatalog>().warn("$reason at $path")
                                }
                                service<ActionRegistry>().update(project, next.skills)
                                index = next
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        logger<SkillCatalog>().warn("Unable to refresh skill actions", failure)
                    }
                    withTimeoutOrNull(RECONCILE_INTERVAL) { changes.receive() }
                    delay(BATCH_WINDOW)
                    changes.tryReceive()
                }
            } finally {
                listener?.cancel()
                watches?.close()
            }
        }
    }

    fun refresh() { changes.trySend(Unit) }

    private suspend fun bases() = readAction {
        val primary = project.basePath?.let(Path::of)
        val roots = ProjectRootManager.getInstance(project).contentRoots
            .filter { it.fileSystem.protocol == com.intellij.openapi.vfs.StandardFileSystems.FILE_PROTOCOL }.map { it.toNioPath() }
        (listOfNotNull(primary) + roots).distinct()
    }

    private suspend fun listen(service: WatchService) {
        try {
            while (currentCoroutineContext().isActive) {
                val key = runInterruptible { service.take() }
                val relevant = key.pollEvents().any { event ->
                    val name = event.context()?.toString()
                    event.kind() == OVERFLOW || event.kind() != ENTRY_MODIFY || name == SKILL_FILE
                }
                if (!key.reset() || relevant) refresh()
            }
        } catch (_: java.nio.file.ClosedWatchServiceException) {
            // Project disposed.
        }
    }

    private fun reconcile(service: WatchService, keys: MutableMap<Path, WatchKey>, paths: Set<Path>) {
        keys.entries.removeIf { (path, key) ->
            if (path in paths && key.isValid) false else { key.cancel(); true }
        }
        for (folder in paths - keys.keys) {
            try {
                keys[folder] = folder.register(service, ENTRY_CREATE, ENTRY_DELETE, ENTRY_MODIFY)
            } catch (_: IOException) {
                // Periodic reconciliation covers directories removed between the scan and registration.
            }
        }
    }

    override fun dispose() {
        service<ActionRegistry>().update(project, emptyMap())
    }

    private companion object {
        val BATCH_WINDOW = 250.milliseconds
        val RECONCILE_INTERVAL = 2.minutes
    }
}
