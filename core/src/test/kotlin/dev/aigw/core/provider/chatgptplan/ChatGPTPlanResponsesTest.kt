package dev.aigw.core.provider.chatgptplan

import com.google.gson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChatGPTPlanResponsesTest {
    @Test
    fun requestUsesInstructionsAndForcesPrivateStreamingResponse() {
        val request = JsonParser.parseString(
            ChatGPTPlanResponses.toResponsesRequest(
                """{"model":"gpt-test","stream":false,"temperature":0.2,"messages":[{"role":"system","content":"Be precise"},{"role":"user","content":"Hello"}]}""",
                "gpt-test",
            ),
        ).asJsonObject
        assertEquals("gpt-test", request.get("model").asString)
        assertEquals(true, request.get("stream").asBoolean)
        assertEquals(false, request.get("store").asBoolean)
        assertEquals("Be precise", request.get("instructions").asString)
        assertEquals(2, request.getAsJsonArray("input").size())
        assertFalse(request.has("temperature"))
    }

    @Test
    fun previewRejectsUnsupportedToolsAndNonTextInput() {
        assertFailsWith<IllegalArgumentException> {
            ChatGPTPlanResponses.toResponsesRequest(
                """{"messages":[{"role":"user","content":"Hi"}],"tools":[{"type":"function"}]}""",
                "gpt-test",
            )
        }
        assertFailsWith<IllegalArgumentException> {
            ChatGPTPlanResponses.toResponsesRequest(
                """{"messages":[{"role":"user","content":[{"type":"image_url","image_url":"https://example.invalid/a.png"}]}]}""",
                "gpt-test",
            )
        }
    }

    @Test
    fun onlyListVisibleModelsWithSlugAreExposed() {
        val models = ChatGPTPlanResponses.parseModels(
            """{"data":[{"slug":"gpt-visible","display_name":"Visible","visibility":"list"},{"slug":"gpt-hidden","visibility":"hidden"},{"id":"no-slug","visibility":"list"}]}""",
        )
        assertEquals(1, models.size)
        assertEquals("gpt-visible", models.single().id)
        assertEquals("Visible", models.single().name)
    }

    @Test
    fun responseCompletedIsRequiredForSuccessfulStream() {
        val translator = ChatGPTPlanResponses.SseTranslator("gpt-test")
        assertTrue(translator.translate("""data: {"type":"response.created"}""").isNotEmpty())
        assertTrue(translator.translate("""data: {"type":"response.output_text.delta","delta":"hello"}""").isNotEmpty())
        translator.translate("""data: {"type":"response.completed"}""")
        assertTrue(translator.completed)
        assertTrue(translator.onFinish().isEmpty())
    }

    @Test
    fun incompleteResponseIsNotReportedAsCompleted() {
        val translator = ChatGPTPlanResponses.SseTranslator("gpt-test")
        val frames = translator.translate(
            """data: {"type":"response.incomplete","response":{"incomplete_details":{"reason":"max_output"}}}""",
        )
        assertFalse(translator.completed)
        assertTrue(frames.joinToString("").contains("ChatGPT Plan 错误"))
    }
}
