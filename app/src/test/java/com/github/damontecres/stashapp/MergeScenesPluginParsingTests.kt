package com.github.damontecres.stashapp

import com.github.damontecres.stashapp.util.plugin.MergeStatusResult
import com.github.damontecres.stashapp.util.plugin.parseMergeCandidates
import com.github.damontecres.stashapp.util.plugin.parseMergePlan
import com.github.damontecres.stashapp.util.plugin.parseMergeStatus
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

class MergeScenesPluginParsingTests {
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

    // Real response for JUC-482 (titles shortened)
    private val candidatesJson =
        """
        {"candidates":[
          {"already_merged":false,"audio_codec":"aac","duration":2934.7,"file":"JUC-482-CD1 T.mp4","height":720,"is_merged":false,"part":1,"scene_id":"65208","size":414547199,"title":"T","video_codec":"h264"},
          {"already_merged":false,"audio_codec":"aac","duration":2993.4,"file":"JUC-482-CD2 T.mp4","height":720,"is_merged":false,"part":2,"scene_id":"65206","size":424175015,"title":"T","video_codec":"h264"},
          {"already_merged":false,"audio_codec":"aac","duration":3435,"file":"JUC-482-CD3 T.mp4","height":720,"is_merged":false,"part":3,"scene_id":"65209","size":465030385,"title":"T","video_codec":"h264"}],
         "code":"JUC-482","message":null,
         "plan":{"ok":true,"order_by":"part","output":"/kh_16t/2026avi/JUC-482 T.mp4","output_name":"JUC-482 T.mp4",
           "parts":[{"duration":2934.7,"file":"JUC-482-CD1 T.mp4","format":"h264 1280x720 yuv420p / aac 44100 2ch","part":1,"scene_id":"65208","size":414547199,"title":"T"}],
           "problems":[],"total_size":1303752599,"warnings":[]},
         "suggested_scene_ids":["65208","65206","65209"]}
        """.trimIndent()

    @Test
    fun parsesCandidates() {
        val r = parseMergeCandidates(parse(candidatesJson))
        assertEquals("JUC-482", r.code)
        assertEquals(3, r.candidates.size)
        assertEquals(listOf("65208", "65206", "65209"), r.suggestedSceneIds)
        val c3 = r.candidates[2]
        assertEquals(3, c3.part)
        assertEquals(3435.0, c3.duration!!, 0.001)
        assertEquals(465030385L, c3.size)
        assertEquals(720, c3.height)
        assertFalse(c3.isMerged)
        assertNull(r.message)
        val plan = r.plan!!
        assertTrue(plan.ok)
        assertEquals("JUC-482 T.mp4", plan.outputName)
        assertEquals("h264 1280x720 yuv420p / aac 44100 2ch", plan.parts[0].format)
        assertEquals(1303752599L, plan.totalSize)
    }

    @Test
    fun parsesCandidatesWithoutSuggestion() {
        val r =
            parseMergeCandidates(
                parse(
                    """{"candidates":[{"already_merged":false,"duration":8397.6,"file":"APKH-112.mp4","height":480,"is_merged":false,"part":null,"scene_id":"1","size":1395291760}],
                    "code":"APKH-112","message":"看不出完整的分集","plan":null,"suggested_scene_ids":[]}""",
                ),
            )
        assertNull(r.plan)
        assertNull(r.candidates[0].part)
        assertTrue(r.suggestedSceneIds.isEmpty())
        assertEquals("看不出完整的分集", r.message)
    }

    @Test
    fun parsesFailedCheck() {
        val plan =
            parseMergePlan(
                parse("""{"ok":false,"problems":["解析度不一致"],"warnings":["影格率不同"],"order_by":"given","parts":[]}"""),
            )
        assertFalse(plan.ok)
        assertEquals(listOf("解析度不一致"), plan.problems)
        assertEquals(listOf("影格率不同"), plan.warnings)
        assertEquals("given", plan.orderBy)
    }

    @Test
    fun parsesStatus() {
        val rejected =
            parseMergeStatus(parse("""{"key":"1-2","status":"REJECTED","problems":["已合併過"],"new_scene_id":"99"}"""))
        assertEquals(MergeStatusResult.STATUS_REJECTED, rejected.status)
        assertEquals("99", rejected.newSceneId)
        assertFalse(rejected.isFinished)

        val running = parseMergeStatus(parse("""{"key":"1-2","status":"RUNNING","step":"Stash 掃描新檔"}"""))
        assertEquals("Stash 掃描新檔", running.step)

        val done =
            parseMergeStatus(
                parse("""{"key":"1-2","status":"SUCCESS","new_scene_id":70001,"subtitles":["a.srt"]}"""),
            )
        assertTrue(done.isFinished)
        assertEquals("70001", done.newSceneId)
        assertEquals(listOf("a.srt"), done.subtitles)

        val none = parseMergeStatus(parse("""{"key":"65206-65208-65209","status":"NONE"}"""))
        assertEquals(MergeStatusResult.STATUS_NONE, none.status)
    }
}
