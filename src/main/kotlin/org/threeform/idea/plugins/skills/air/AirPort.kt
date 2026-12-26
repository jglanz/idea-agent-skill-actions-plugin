package org.threeform.idea.plugins.skills.air

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

internal val LOOKUP_TIMEOUT = 25.seconds
internal const val DEFAULT_HISTORY_DAYS = 1
internal val HISTORY_DAYS_RANGE = DEFAULT_HISTORY_DAYS..Int.MAX_VALUE

internal data class DestinationId(val agent: String, val session: String? = null)

internal data class Destination(
    val id: DestinationId,
    val agentName: String,
    val title: String? = null,
    val directory: String? = null,
    val updatedAt: Long = 0,
    val cloud: Boolean = false,
    val legacyThreadId: String? = null,
) {
    val isNew get() = id.session == null
    val label get() = when {
        !isNew -> "$title  ·  $agentName"
        cloud -> "New $agentName session (cloud)"
        else -> "New $agentName session"
    }
}

internal data class Choices(val entries: List<Destination>, val notice: String? = null) {
    fun preferred(previous: DestinationId?) =
        entries.firstOrNull { it.id == previous } ?: entries.firstOrNull { it.isNew } ?: entries.firstOrNull()
}

internal sealed interface Outcome {
    data class Sent(val id: DestinationId?) : Outcome
    data class Rejected(val message: String) : Outcome
    data object Uncertain : Outcome
}

internal typealias Delivery = suspend (String) -> Outcome

/** A null capability means unavailable. An empty catalog is authoritative. */
internal interface AirPort {
    suspend fun agents(): List<Destination>? = null
    suspend fun sessions(refresh: Boolean, agentId: String? = null): List<Destination>? = null
    suspend fun prepare(destination: Destination): Delivery? = null
}

internal class AirUnavailable(message: String) : Exception(message)

internal class AirRouter(
    private val ports: List<AirPort>,
    private val editorSessions: suspend () -> List<Destination>,
) {
    private suspend fun <T> resolve(operation: suspend (AirPort) -> T?): T? {
        for (port in ports) {
            try {
                operation(port)?.let { return it }
            } catch (_: LinkageError) {
                // An Air update may remove a single method while other operations still work.
            }
        }
        return null
    }

    suspend fun choices(
        refresh: Boolean = false,
        historyDays: Int = DEFAULT_HISTORY_DAYS,
        nowMillis: Long = System.currentTimeMillis(),
    ): Choices {
        val agents = resolve { it.agents() }
        val catalog = resolve { it.sessions(refresh) }
        val since = nowMillis - historyDays.coerceIn(HISTORY_DAYS_RANGE).days.inWholeMilliseconds
        // Open conversation editors have no activity timestamp and are live views, outside the history catalog.
        val sessions = catalog?.filter { it.updatedAt >= since } ?: editorSessions()
        val notices = listOfNotNull(
            if (catalog == null) "Only open Air conversations are available." else null,
            if (agents == null) "Starting a new session is unavailable." else null,
        )
        return Choices(
            (sessions.sortedByDescending { it.updatedAt } + agents.orEmpty()).distinctBy { it.id },
            notices.takeIf { it.isNotEmpty() }?.joinToString(" "),
        )
    }

    /** Resolve before dispatch. Once the backend has been called, never try a second route. */
    suspend fun submit(selected: Destination, prompt: String): Outcome {
        val current = withTimeoutOrNull(LOOKUP_TIMEOUT) {
            val candidates = if (selected.isNew) resolve { it.agents() } else {
                resolve { it.sessions(refresh = true, agentId = selected.id.agent) } ?: editorSessions()
            }
            candidates?.singleOrNull { it.id == selected.id }
        }
        if (current == null || current.directory != selected.directory || current.cloud != selected.cloud) {
            return Outcome.Rejected("This Air session or agent is no longer available. Refresh the list.")
        }
        val deliver = resolve { it.prepare(current) }
            ?: return Outcome.Rejected("This Air version cannot send to the selected destination.")
        return try {
            withTimeoutOrNull(SEND_TIMEOUT) { deliver(prompt) } ?: Outcome.Uncertain
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Outcome.Uncertain
        } catch (_: LinkageError) {
            Outcome.Uncertain
        }
    }

    private companion object {
        val SEND_TIMEOUT = 60.seconds
    }
}
