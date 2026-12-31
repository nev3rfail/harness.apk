package apk.harness.intents

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IntentRequestTest {

    private fun parse(json: String): IntentRequest = intentRequestOf(JSONObject(json)).getOrThrow()

    private fun refusal(json: String): String =
        (intentRequestOf(JSONObject(json)).exceptionOrNull() as IntentRefusal).message!!

    @Test
    fun `an empty request is an activity start with nothing set`() {
        assertEquals(IntentRequest(), parse("{}"))
    }

    @Test
    fun `every field is read`() {
        val request = parse(
            """{"mode":"activity_result","action":"android.intent.action.PICK","data":"content://contacts/people",
               "type":"vnd.android.cursor.dir/phone_v2","categories":["android.intent.category.DEFAULT"],
               "package":"com.android.contacts","component":"com.android.contacts/.Pick",
               "flags":["FLAG_ACTIVITY_CLEAR_TOP",1],"chooser":true,"grant_write":true,"timeout_seconds":30}""",
        )
        assertEquals(
            IntentRequest(
                mode = Mode.ActivityResult,
                action = "android.intent.action.PICK",
                data = "content://contacts/people",
                type = "vnd.android.cursor.dir/phone_v2",
                categories = listOf("android.intent.category.DEFAULT"),
                packageName = "com.android.contacts",
                component = "com.android.contacts/.Pick",
                flagNames = listOf("FLAG_ACTIVITY_CLEAR_TOP"),
                flagBits = 1,
                chooser = true,
                grantWrite = true,
                timeoutSeconds = 30,
            ),
            request,
        )
    }

    @Test
    fun `every mode is a word`() {
        for (mode in Mode.entries) assertEquals(mode, parse("""{"mode":"${mode.word}"}""").mode)
        assertTrue("activity_result" in refusal("""{"mode":"call"}"""))
    }

    @Test
    fun `plain extras take their type from the JSON`() {
        val extras = parse(
            """{"extras":{"s":"a","b":true,"i":3,"l":4000000000,"d":2.5,"a":["x","y"]}}""",
        ).extras
        assertEquals(
            mapOf(
                "s" to Extra.Text("a"),
                "b" to Extra.Flag(true),
                "i" to Extra.IntValue(3),
                "l" to Extra.LongValue(4000000000),
                "d" to Extra.DoubleValue(2.5),
                "a" to Extra.TextArray(listOf("x", "y")),
            ),
            extras,
        )
    }

    @Test
    fun `typed extras take the named type`() {
        val extras = parse(
            """{"extras":{
                "s":{"type":"string","value":"a"},
                "i":{"type":"int","value":"7"},
                "l":{"type":"long","value":3},
                "f":{"type":"float","value":1.5},
                "d":{"type":"double","value":2},
                "b":{"type":"boolean","value":"false"},
                "u":{"type":"uri","value":"geo:0,0"},
                "f1":{"type":"file","value":"/sdcard/a.jpg"},
                "sa":{"type":"string_array","value":["a"]},
                "sl":{"type":"string_list","value":["a","b"]},
                "ia":{"type":"int_array","value":[1,2]},
                "la":{"type":"long_array","value":[5000000000]},
                "ul":{"type":"uri_list","value":["content://a/1"]},
                "fl":{"type":"file_list","value":["/a","/b"]}
            }}""",
        ).extras
        assertEquals(Extra.Text("a"), extras["s"])
        assertEquals(Extra.IntValue(7), extras["i"])
        assertEquals(Extra.LongValue(3), extras["l"])
        assertEquals(Extra.FloatValue(1.5f), extras["f"])
        assertEquals(Extra.DoubleValue(2.0), extras["d"])
        assertEquals(Extra.Flag(false), extras["b"])
        assertEquals(Extra.UriValue("geo:0,0"), extras["u"])
        assertEquals(Extra.FileValue("/sdcard/a.jpg"), extras["f1"])
        assertEquals(Extra.TextArray(listOf("a")), extras["sa"])
        assertEquals(Extra.TextList(listOf("a", "b")), extras["sl"])
        assertEquals(Extra.IntArrayValue(listOf(1, 2)), extras["ia"])
        assertEquals(Extra.LongArrayValue(listOf(5000000000)), extras["la"])
        assertEquals(Extra.UriList(listOf("content://a/1")), extras["ul"])
        assertEquals(Extra.FileList(listOf("/a", "/b")), extras["fl"])
    }

    @Test
    fun `the files are the data file and every file extra`() {
        val request = parse(
            """{"data_file":"/d","extras":{"one":{"type":"file","value":"/e"},"many":{"type":"file_list","value":["/f","/g"]}}}""",
        )
        assertEquals(listOf("/d", "/f", "/g", "/e"), request.files)
    }

    @Test
    fun `a value that does not fit its type is refused by name`() {
        assertTrue("extras.n" in refusal("""{"extras":{"n":{"type":"int","value":4000000000}}}"""))
        assertTrue("extras.n" in refusal("""{"extras":{"n":{"type":"int","value":1.5}}}"""))
        assertTrue("extras.n" in refusal("""{"extras":{"n":{"type":"boolean","value":"yes"}}}"""))
        assertTrue("extras.n" in refusal("""{"extras":{"n":{"type":"string_list","value":[1]}}}"""))
        assertTrue("extras.n" in refusal("""{"extras":{"n":["a",1]}}"""))
        assertTrue("no type bundle" in refusal("""{"extras":{"n":{"type":"bundle","value":{}}}}"""))
    }

    @Test
    fun `a nested object without a type is refused as a bundle`() {
        assertTrue("nested bundles" in refusal("""{"extras":{"n":{"a":1}}}"""))
    }

    @Test
    fun `a relative path is refused`() {
        assertTrue("absolute" in refusal("""{"data_file":"notes.md"}"""))
        assertTrue("absolute" in refusal("""{"extras":{"f":{"type":"file","value":"a.jpg"}}}"""))
        assertTrue("absolute" in refusal("""{"extras":{"f":{"type":"file_list","value":["/a","b"]}}}"""))
    }

    @Test
    fun `a file URI is refused with the field that sends a path`() {
        assertTrue("data_file" in refusal("""{"data":"file:///sdcard/a.pdf"}"""))
        assertTrue("extras.u" in refusal("""{"extras":{"u":{"type":"uri","value":"FILE:///a"}}}"""))
        assertTrue("extras.u" in refusal("""{"extras":{"u":{"type":"uri_list","value":["content://a/1","file:///a"]}}}"""))
    }

    @Test
    fun `data and a data file together are refused`() {
        assertTrue("give one" in refusal("""{"data":"https://a","data_file":"/a"}"""))
    }

    @Test
    fun `a component without its class is refused`() {
        assertTrue("package/class" in refusal("""{"component":"com.example"}"""))
        assertTrue("package/class" in refusal("""{"component":"com.example/"}"""))
    }

    @Test
    fun `a flag is a constant's name or an integer`() {
        assertEquals(listOf("FLAG_ACTIVITY_NO_HISTORY"), parse("""{"flags":"FLAG_ACTIVITY_NO_HISTORY"}""").flagNames)
        assertEquals(0x10000000 or 4, parse("""{"flags":[268435456,4]}""").flagBits)
        assertTrue("FLAG_ACTIVITY_CLEAR_TOP" in refusal("""{"flags":["clear top"]}"""))
        assertEquals(Int.MIN_VALUE, parse("""{"flags":[2147483648]}""").flagBits)
        assertTrue("32-bit" in refusal("""{"flags":[4294967296]}"""))
    }

    @Test
    fun `the chooser is for activities only`() {
        assertTrue(parse("""{"chooser":true}""").chooser)
        assertTrue("chooser" in refusal("""{"mode":"broadcast","chooser":true}"""))
    }

    @Test
    fun `the timeout is a whole number of seconds within an hour`() {
        assertEquals(DEFAULT_TIMEOUT_SECONDS, parse("{}").timeoutSeconds)
        assertEquals(5, parse("""{"timeout_seconds":5}""").timeoutSeconds)
        assertTrue("timeout_seconds" in refusal("""{"timeout_seconds":0}"""))
        assertTrue("timeout_seconds" in refusal("""{"timeout_seconds":3601}"""))
        assertTrue("timeout_seconds" in refusal("""{"timeout_seconds":"soon"}"""))
    }

    @Test
    fun `a string field given another type is refused`() {
        assertTrue("action" in refusal("""{"action":3}"""))
    }

    @Test
    fun `an ok reply carries its data, extras, clip and content`() {
        val reply = IntentReply(
            code = RESULT_OK,
            data = "content://media/1",
            type = "image/jpeg",
            extras = mapOf("count" to 2, "nested" to mapOf("on" to true), "list" to listOf("a"), "ints" to intArrayOf(1, 2)),
            clip = listOf("content://media/1"),
            content = listOf(Content("content://media/1", file = "/tmp/1.jpg", rows = listOf(mapOf("_size" to 10L, "name" to null)))),
        )
        val json = replyJson(reply)
        assertEquals("ok", json.getString("result"))
        assertEquals("content://media/1", json.getString("data"))
        assertEquals("image/jpeg", json.getString("type"))
        val extras = json.getJSONObject("extras")
        assertEquals(2, extras.getInt("count"))
        assertTrue(extras.getJSONObject("nested").getBoolean("on"))
        assertEquals("a", extras.getJSONArray("list").getString(0))
        assertEquals(2, extras.getJSONArray("ints").getInt(1))
        assertEquals("content://media/1", json.getJSONArray("clip").getString(0))
        val content = json.getJSONArray("content").getJSONObject(0)
        assertEquals("/tmp/1.jpg", content.getString("file"))
        val row = content.getJSONArray("rows").getJSONObject(0)
        assertEquals(10L, row.getLong("_size"))
        assertTrue(row.isNull("name"))
        assertFalse(json.has("note"))
    }

    @Test
    fun `a canceled reply with nothing says the operator backed out`() {
        val json = replyJson(IntentReply(code = RESULT_CANCELED))
        assertEquals("canceled", json.getString("result"))
        assertEquals(CANCELED_NOTE, json.getString("note"))
    }

    @Test
    fun `a canceled reply with data carries no note, and another code is its number`() {
        assertFalse(replyJson(IntentReply(code = RESULT_CANCELED, data = "x")).has("note"))
        assertEquals(5, replyJson(IntentReply(code = 5)).getInt("result"))
    }

    @Test
    fun `values JSON cannot hold become text`() {
        assertEquals("NaN", jsonValue(Double.NaN))
        assertEquals("abc", jsonValue(charArrayOf('a', 'b', 'c')))
        assertEquals("x", jsonValue(object { override fun toString() = "x" }))
        assertEquals(JSONObject.NULL, jsonValue(null))
        assertEquals(1, (jsonValue(arrayOf("a", null)) as JSONArray).let { if (it.isNull(1)) 1 else 0 })
    }

    @Test
    fun `every outcome has an answer, and only the replies are not errors`() {
        assertEquals(false, answerOf(IntentOutcome.Started("Firefox (org.mozilla.firefox)")).second)
        assertEquals("Started Firefox (org.mozilla.firefox)", answerOf(IntentOutcome.Started("Firefox (org.mozilla.firefox)")).first)
        assertEquals(true, answerOf(IntentOutcome.NoHandler).second)
        assertEquals(true, answerOf(IntentOutcome.Failed("no")).second)
        assertEquals(true, answerOf(IntentOutcome.NotShown).second)
        assertTrue("30 s" in answerOf(IntentOutcome.TimedOut(30)).first)
        assertEquals("ok", JSONObject(answerOf(IntentOutcome.Replied(IntentReply(RESULT_OK))).first).getString("result"))
        val broadcast = JSONObject(answerOf(IntentOutcome.Broadcast(3, "d", mapOf("k" to "v"))).first)
        assertEquals(3, broadcast.getInt("result_code"))
        assertEquals("d", broadcast.getString("result_data"))
        assertEquals("v", broadcast.getJSONObject("result_extras").getString("k"))
    }
}
