package org.threeform.idea.plugins.skills.air

import com.google.gson.JsonObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.threeform.idea.plugins.skills.model.ContextValue
import java.io.IOException

class AirRouterTest {
    private val first = Destination(DestinationId(AGENT, FIRST), AGENT, TITLE, updatedAt = System.currentTimeMillis())
    private val second = first.copy(id = DestinationId(AGENT, SECOND))
    private val create = Destination(DestinationId(AGENT), AGENT)
    private var scans = 0

    private inner class TestPort(
        var existing: List<Destination>? = null,
        val new: List<Destination>? = null,
        var send: Delivery? = null,
    ) : AirPort {
        var lookups = 0
        var prepared = 0
        override suspend fun agents() = new
        override suspend fun sessions(refresh: Boolean, agentId: String?): List<Destination>? {
            lookups++
            return existing
        }
        override suspend fun prepare(destination: Destination): Delivery? {
            prepared++
            return send
        }
    }

    private fun router(vararg ports: AirPort) = AirRouter(ports.toList()) {
        scans++
        listOf(first, first)
    }

    @Test fun emptyPublicCatalogIsAuthoritative() = runBlocking {
        val fallback = TestPort(listOf(first))
        val result = router(TestPort(emptyList()), fallback).choices()
        assertTrue(result.entries.isEmpty())
        assertEquals(0, fallback.lookups)
        assertEquals(0, scans)
    }

    @Test fun oneDayIsRollingInclusiveAndNeverHidesNewSessionOptions() = runBlocking {
        val boundary = first.copy(updatedAt = NOW - DAY_MILLIS)
        val stale = second.copy(updatedAt = boundary.updatedAt - 1)
        val picker = router(TestPort(listOf(stale, boundary), listOf(create)))
        val today = picker.choices(nowMillis = NOW)
        assertEquals(listOf(boundary, create), today.entries)
        assertEquals(create, today.preferred(stale.id))
        val longer = picker.choices(historyDays = EXTENDED_DAYS, nowMillis = NOW)
        assertEquals(listOf(boundary, stale, create), longer.entries)
        assertEquals(stale, longer.preferred(stale.id))
    }

    @Test fun combinesPublicAgentsWithInternalSessionsBeforeScanning() = runBlocking {
        val primary = TestPort(new = listOf(create))
        val fallback = TestPort(listOf(first, second))
        val result = router(primary, fallback).choices()
        assertEquals(listOf(first, second, create), result.entries)
        assertEquals(second, result.preferred(second.id))
        assertEquals(create, result.preferred(DestinationId(AGENT, MISSING)))
        assertEquals(0, scans)
    }

    @Test fun linkageFailureFallsBackAndDeduplicates() = runBlocking {
        val broken = object : AirPort {
            override suspend fun sessions(refresh: Boolean, agentId: String?): List<Destination> = throw NoSuchMethodError()
        }
        val choices = router(broken).choices()
        assertEquals(listOf(first), choices.entries)
        assertNotNull(choices.notice)
        assertEquals(1, scans)
    }

    @Test fun submissionRefreshesOnlyTheSelectedAgentAndRejectsACachedSession() = runBlocking {
        val port = object : AirPort {
            override suspend fun sessions(refresh: Boolean, agentId: String?): List<Destination> {
                if (!refresh) return listOf(first)
                assertEquals(AGENT, agentId)
                return emptyList()
            }
            override suspend fun prepare(destination: Destination): Delivery = error("Stale selection")
        }
        val router = router(port)
        assertEquals(first, router.choices().entries.single())
        assertTrue(router.submit(first, PROMPT) is Outcome.Rejected)
        assertEquals(0, scans)
    }

    @Test fun renamePreservesIdentityAndClosingRejectsStaleSelection() = runBlocking {
        val port = TestPort(listOf(first, second.copy(title = RENAME))) { Outcome.Sent(second.id) }
        val router = router(port)
        assertEquals(Outcome.Sent(second.id), router.submit(second, PROMPT))
        port.existing = listOf(first)
        assertTrue(router.submit(second, PROMPT) is Outcome.Rejected)
        assertEquals(1, port.prepared)
    }

    @Test fun uncertainOutcomeAndRejectionNeverTriggerASecondSend() = runBlocking {
        val primary = TestPort(listOf(first)) { throw IOException() }
        val secondary = TestPort(listOf(first)) { error("Should not retry") }
        val router = router(primary, secondary)
        assertSame(Outcome.Uncertain, router.submit(first, PROMPT))
        primary.send = { Outcome.Rejected(DENIED) }
        assertEquals(Outcome.Rejected(DENIED), router.submit(first, PROMPT))
        assertEquals(0, secondary.prepared)
    }

    @Test fun selectedWorkspaceMustRemainTheSameEvenWhenTheTitleAndIdMatch() = runBlocking {
        val selected = first.copy(directory = PROJECT_A)
        val port = TestPort(listOf(selected.copy(directory = PROJECT_B)))
        assertTrue(router(port).submit(selected, PROMPT) is Outcome.Rejected)
        assertEquals(0, port.prepared)
    }

    @Test fun dispatchCanUseAnInternalMethodWithAPublicCatalog() = runBlocking {
        val catalog = TestPort(listOf(first))
        val transport = TestPort { Outcome.Sent(first.id) }
        assertEquals(Outcome.Sent(first.id), router(catalog, transport).submit(first, PROMPT))
        assertEquals(0, transport.lookups)
        assertEquals(1, transport.prepared)
        assertEquals(0, scans)
    }

    @Test fun visibleConversationCannotBeSentToWithoutADeliveryMethod() = runBlocking {
        val router = router(TestPort())
        val visible = router.choices().entries.single()
        assertTrue(router.submit(visible, PROMPT) is Outcome.Rejected)
    }

    @Test fun newSessionReturnsTheCreatedIdentity() = runBlocking {
        val port = TestPort(emptyList(), listOf(create)) { prompt ->
            assertEquals(PROMPT, prompt)
            Outcome.Sent(first.id)
        }
        assertEquals(Outcome.Sent(first.id), router(port).submit(create, PROMPT))
        assertEquals(1, port.prepared)
    }

    @Test fun validatesModelOutputAndRejectsValues() {
        val fields = SchemaCodec.parse(response(VALID_SCHEMA))
        assertEquals(ContextValue.DIRECTORY, fields.single().context)
        assertTrue(fields.single().required)
        for (bad in listOf(INVALID_SCHEMA, EMPTY_SCHEMA, REPEATED_SCHEMA)) {
            assertThrows(IllegalArgumentException::class.java) { SchemaCodec.parse(response(bad)) }
        }
    }

    @Test fun canUseBothConfiguredAirApiFormats() {
        val block = JsonObject().apply { addProperty(TEXT, VALID_SCHEMA) }
        val payload = """{"content":[$block]}"""
        assertEquals(SchemaCodec.parse(response(VALID_SCHEMA)), SchemaCodec.parse(payload, anthropic = true))
        for (anthropic in listOf(false, true)) {
            val request = SchemaCodec.request(AGENT, PROMPT, anthropic)
            assertTrue(PROMPT in request)
            assertFalse(FIRST in request)
        }
    }

    private fun response(contents: String): String {
        val message = JsonObject().apply { addProperty(CONTENT, contents) }
        return """{"choices":[{"message":$message}]}"""
    }

    private companion object {
        const val DAY_MILLIS = 86_400_000L
        const val EXTENDED_DAYS = 2
        const val NOW = 1_800_000_000_000L
        const val CONTENT = "content"
        const val TEXT = "text"
        const val AGENT = "Codex"
        const val FIRST = "first-session"
        const val SECOND = "second-session"
        const val PROJECT_A = "/project/a"
        const val PROJECT_B = "/project/b"
        const val MISSING = "inactive"
        const val TITLE = "Same title"
        const val RENAME = "Renamed"
        const val PROMPT = "Run this skill"
        const val DENIED = "Permission denied"
        const val FIELD = """{"name":"Directory","context":"DIRECTORY","required":true}"""
        const val VALID_SCHEMA = "[$FIELD]"
        const val REPEATED_SCHEMA = "[$FIELD,$FIELD]"
        const val INVALID_SCHEMA = """[{"name":"Directory","context":"DIRECTORY","required":true,"value":"leak"}]"""
        const val EMPTY_SCHEMA = "[]"
    }
}
