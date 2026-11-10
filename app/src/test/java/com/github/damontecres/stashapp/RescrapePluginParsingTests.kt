package com.github.damontecres.stashapp

import com.github.damontecres.stashapp.util.plugin.parseRescrapeApply
import com.github.damontecres.stashapp.util.plugin.parseRescrapeCandidates
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RescrapePluginParsingTests {
    private fun toTree(e: JsonElement): Any? =
        when (e) {
            is JsonNull -> null
            is JsonObject -> e.mapValues { toTree(it.value) }
            is JsonArray -> e.map { toTree(it) }
            is JsonPrimitive ->
                when {
                    e.isString -> e.content
                    e.content == "true" -> true
                    e.content == "false" -> false
                    else -> e.content.toLongOrNull() ?: e.content.toDouble()
                }
        }

    private fun parse(json: String): Any? = toTree(Json.parseToJsonElement(json))

    private val javbus2012 = "https://www.javbus.com/ja/SW-089_2012-02-07"

    private val candidatesJson =
        """
        {
          "scene": {"id": "58605", "code": "SW-089", "files": ["SW-089 x"]},
          "file_code": "SW-089",
          "status": "DUPE",
          "state": "picked",
          "recommended": "$javbus2012",
          "candidates": [
            { "source": "MetaTube", "title": "current", "code": "SW-089", "date": "2014-11-01",
              "studio": "プラム", "performers": [],
              "url": "https://www.javbus.com/ja/SW-089_2014-11-01", "score": 0.0, "current": true },
            { "source": "MetaTube", "title": "best", "code": "SW-089", "date": "2012-02-07",
              "studio": "SWITCH", "performers": ["羽田桃子", "おぐりみく", "真鍋紗愛"],
              "url": "$javbus2012", "score": 10.0, "current": false },
            { "source": "MetaTube", "title": "second", "code": "SW-089", "date": "2012-01-07",
              "studio": "SWITCH", "performers": ["樹花凜"],
              "url": "https://www.jav321.com/video/1sw00089", "score": 10, "current": false },
            { "title": "no url", "score": 99.0 }
          ]
        }
        """.trimIndent()

    @Test
    fun candidates() {
        val r = parseRescrapeCandidates(parse(candidatesJson))
        assertEquals("SW-089", r.fileCode)
        assertEquals("DUPE", r.status)
        assertEquals("picked", r.state)
        assertEquals(javbus2012, r.recommended)
        assertNull(r.ok)
        // candidate without url dropped
        assertEquals(3, r.candidates.size)
        assertEquals(listOf("best", "second", "current"), r.candidates.map { it.title })
        assertEquals(javbus2012, r.candidates[0].url)
        assertEquals(listOf("羽田桃子", "おぐりみく", "真鍋紗愛"), r.candidates[0].performers)
        assertEquals(10.0, r.candidates[1].score, 0.0)
        assertTrue(r.candidates[2].current)
        assertFalse(r.candidates[0].current)
        assertEquals(javbus2012, r.recommendedCandidate?.url)
    }

    @Test
    fun manualCodeEchoPresent() {
        val r =
            parseRescrapeCandidates(
                parse("""{"file_code": null, "manual_code": "ABP-430", "state": "none", "candidates": []}"""),
            )
        assertEquals("ABP-430", r.manualCode)
    }

    @Test
    fun manualCodeEchoAbsent() {
        assertNull(parseRescrapeCandidates(parse(candidatesJson)).manualCode)
        assertNull(parseRescrapeCandidates(parse("""{"manual_code": "  ", "candidates": []}""")).manualCode)
    }

    @Test
    fun candidatesNoneAndNullCode() {
        val r =
            parseRescrapeCandidates(
                parse("""{"file_code": null, "status": "NOCODE", "state": "none", "recommended": null, "candidates": []}"""),
            )
        assertNull(r.fileCode)
        assertNull(r.recommended)
        assertTrue(r.candidates.isEmpty())
        val sparse = parseRescrapeCandidates(parse("""{"candidates":[{"url":"u","title":"t"}]}"""))
        assertEquals(1, sparse.candidates.size)
        assertEquals(0.0, sparse.candidates[0].score, 0.0)
    }

    @Test
    fun applyFailure() {
        val r =
            parseRescrapeApply(
                parse("""{ "ok": false, "error": "網址的番號 SW-098 和檔名的 SW-089 不同，不寫入", "scene": {} }"""),
            )
        assertFalse(r.ok)
        assertEquals("網址的番號 SW-098 和檔名的 SW-089 不同，不寫入", r.error)
    }

    @Test
    fun applySuccess() {
        val r =
            parseRescrapeApply(
                parse("""{ "ok": true, "source": "MetaTube", "applied": {"title": "T", "code": "SW-089"}, "scene": {} }"""),
            )
        assertTrue(r.ok)
        assertNull(r.error)
        assertEquals("T", r.appliedTitle)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rootNotMapCandidates() {
        parseRescrapeCandidates("oops")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rootNotMapApply() {
        parseRescrapeApply(null)
    }
}
