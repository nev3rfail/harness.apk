package apk.harness.location

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FixTest {
    private val fix = Fix(
        latitude = 52.3676,
        longitude = 4.9041,
        accuracyMetres = 5f,
        altitudeMetres = 2.5,
        provider = "fused",
        timeMillis = 1_798_711_200_000L, // 2026-12-31T10:00:00Z
        ageMillis = 1_400L,
    )

    @Test
    fun `a fix answers every field it has`() {
        val (text, error) = locationAnswerOf(LocationOutcome.Found(fix, fresh = true))
        val json = JSONObject(text)

        assertFalse(error)
        assertEquals(52.3676, json.getDouble("latitude"), 0.0)
        assertEquals(4.9041, json.getDouble("longitude"), 0.0)
        assertEquals(5.0, json.getDouble("accuracy_m"), 0.0)
        assertEquals(2.5, json.getDouble("altitude_m"), 0.0)
        assertEquals("fused", json.getString("provider"))
        assertEquals("2026-12-31T10:00:00Z", json.getString("time"))
        assertEquals(1, json.getLong("age_seconds"))
        assertTrue(json.getBoolean("fresh"))
    }

    @Test
    fun `a fix without accuracy or altitude leaves them out`() {
        val bare = fix.copy(accuracyMetres = null, altitudeMetres = null)
        val json = JSONObject(locationAnswerOf(LocationOutcome.Found(bare, fresh = false)).first)

        assertFalse(json.has("accuracy_m"))
        assertFalse(json.has("altitude_m"))
        assertFalse(json.getBoolean("fresh"))
    }

    @Test
    fun `a current fix answers fresh`() {
        assertEquals(LocationOutcome.Found(fix, fresh = true), outcomeAfter(fix, listOf(fix.copy(ageMillis = 0)), 30))
    }

    @Test
    fun `no current fix answers the newest last known one, not fresh`() {
        val old = fix.copy(provider = "network", ageMillis = 600_000)
        val newer = fix.copy(provider = "gps", ageMillis = 60_000)

        assertEquals(LocationOutcome.Found(newer, fresh = false), outcomeAfter(null, listOf(old, newer), 30))
    }

    @Test
    fun `no fix at all says how long it waited`() {
        val outcome = outcomeAfter(null, emptyList(), 30)

        assertEquals(LocationOutcome.NoFix(30), outcome)
        val (text, error) = locationAnswerOf(outcome)
        assertTrue(error)
        assertTrue(text, "30 s" in text)
    }

    @Test
    fun `fused alone is asked when it is there`() {
        assertEquals(listOf("fused"), providersToAsk(listOf("passive", "gps", "network", "fused")))
    }

    @Test
    fun `without fused, gps and network are asked and passive is not`() {
        assertEquals(listOf("gps", "network"), providersToAsk(listOf("passive", "gps", "network")))
        assertEquals(emptyList<String>(), providersToAsk(listOf("passive")))
    }

    @Test
    fun `timeout defaults to 30 and takes whole seconds from 1 to 120`() {
        assertEquals(30, timeoutOf(JSONObject()).getOrThrow())
        assertEquals(5, timeoutOf(JSONObject().put("timeout_seconds", 5)).getOrThrow())
        assertEquals(120, timeoutOf(JSONObject().put("timeout_seconds", 120.0)).getOrThrow())
        assertTrue(timeoutOf(JSONObject().put("timeout_seconds", 0)).isFailure)
        assertTrue(timeoutOf(JSONObject().put("timeout_seconds", 121)).isFailure)
        assertTrue(timeoutOf(JSONObject().put("timeout_seconds", 2.5)).isFailure)
        assertTrue(timeoutOf(JSONObject().put("timeout_seconds", "ten")).isFailure)
    }

    @Test
    fun `every error is a sentence that says what to do`() {
        val errors = listOf(
            LocationOutcome.Off,
            LocationOutcome.Denied("dev.harness"),
            LocationOutcome.NotShown,
            LocationOutcome.Unanswered,
            LocationOutcome.NoFix(30),
        )
        for (outcome in errors) {
            val (text, error) = locationAnswerOf(outcome)
            assertTrue(error)
            assertTrue(text, text.endsWith("."))
        }
        assertTrue(locationAnswerOf(LocationOutcome.Off).first.contains("android.settings.LOCATION_SOURCE_SETTINGS"))
        assertTrue(locationAnswerOf(LocationOutcome.Denied("dev.harness")).first.contains("package:dev.harness"))
    }
}
