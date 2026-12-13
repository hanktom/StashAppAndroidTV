package com.github.damontecres.stashapp.util.plugin

const val MERGE_SCENES_PLUGIN_ID = "merge_scenes"

data class MergeCandidate(
    val sceneId: String,
    val title: String?,
    val file: String?,
    /** Part number read from the file name; null when it cannot be told */
    val part: Int?,
    val duration: Double?,
    val height: Int?,
    val videoCodec: String?,
    val audioCodec: String?,
    val size: Long?,
    /** This scene is itself the output of a merge */
    val isMerged: Boolean,
    /** This scene was already merged into another one (has the "可刪" tag) */
    val alreadyMerged: Boolean,
)

data class MergePart(
    val sceneId: String,
    val title: String?,
    val file: String?,
    val part: Int?,
    val duration: Double?,
    val format: String?,
    val size: Long?,
)

data class MergePlan(
    val ok: Boolean,
    val problems: List<String>,
    val warnings: List<String>,
    val orderBy: String?,
    val output: String?,
    val outputName: String?,
    val totalSize: Long?,
    val parts: List<MergePart>,
)

data class MergeCandidatesResult(
    val code: String?,
    val candidates: List<MergeCandidate>,
    val suggestedSceneIds: List<String>,
    val plan: MergePlan?,
    val message: String?,
)

/** Response of both `merge` and `status` */
data class MergeStatusResult(
    val key: String?,
    /** NONE, QUEUED, RUNNING, SUCCESS, FAILED, or REJECTED (merge only) */
    val status: String,
    val step: String?,
    val message: String?,
    val error: String?,
    val problems: List<String>,
    val newSceneId: String?,
    val output: String?,
    val subtitles: List<String>,
    val plan: MergePlan?,
) {
    val isFinished: Boolean
        get() = status == STATUS_SUCCESS || status == STATUS_FAILED

    companion object {
        const val STATUS_NONE = "NONE"
        const val STATUS_QUEUED = "QUEUED"
        const val STATUS_RUNNING = "RUNNING"
        const val STATUS_SUCCESS = "SUCCESS"
        const val STATUS_FAILED = "FAILED"
        const val STATUS_REJECTED = "REJECTED"
    }
}

private fun Any?.asMap(): Map<*, *>? = this as? Map<*, *>

private fun Any?.asString(): String? =
    when (this) {
        null -> null
        is String -> this.ifBlank { null }
        is Number, is Boolean -> toString()
        else -> null
    }

private fun Any?.asDoubleOrNull(): Double? =
    when (this) {
        is Number -> toDouble()
        is String -> toDoubleOrNull()
        else -> null
    }

private fun Any?.asLongOrNull(): Long? =
    when (this) {
        is Number -> toLong()
        is String -> toLongOrNull() ?: toDoubleOrNull()?.toLong()
        else -> null
    }

private fun Any?.asIntOrNull(): Int? = asLongOrNull()?.toInt()

private fun Any?.asBoolean(): Boolean? =
    when (this) {
        is Boolean -> this
        is String -> lowercase().toBooleanStrictOrNull()
        is Number -> toInt() != 0
        else -> null
    }

/** Accepts a list of strings, or a single string (wrapped into a list) */
private fun Any?.asStringList(): List<String> =
    when (this) {
        is List<*> -> mapNotNull { it.asString() }
        else -> listOfNotNull(asString())
    }

private fun requireRoot(raw: Any?): Map<*, *> =
    raw as? Map<*, *>
        ?: throw IllegalArgumentException(
            "Unexpected merge_scenes plugin response, expected an object but got ${raw?.let { it::class.simpleName } ?: "null"}",
        )

private fun parseCandidate(raw: Any?): MergeCandidate? {
    val map = raw.asMap() ?: return null
    val sceneId = map["scene_id"].asString() ?: return null
    return MergeCandidate(
        sceneId = sceneId,
        title = map["title"].asString(),
        file = map["file"].asString(),
        part = map["part"].asIntOrNull(),
        duration = map["duration"].asDoubleOrNull(),
        height = map["height"].asIntOrNull(),
        videoCodec = map["video_codec"].asString(),
        audioCodec = map["audio_codec"].asString(),
        size = map["size"].asLongOrNull(),
        isMerged = map["is_merged"].asBoolean() ?: false,
        alreadyMerged = map["already_merged"].asBoolean() ?: false,
    )
}

private fun parsePart(raw: Any?): MergePart? {
    val map = raw.asMap() ?: return null
    val sceneId = map["scene_id"].asString() ?: return null
    return MergePart(
        sceneId = sceneId,
        title = map["title"].asString(),
        file = map["file"].asString(),
        part = map["part"].asIntOrNull(),
        duration = map["duration"].asDoubleOrNull(),
        format = map["format"].asString(),
        size = map["size"].asLongOrNull(),
    )
}

private fun parsePlanOrNull(raw: Any?): MergePlan? {
    val map = raw.asMap() ?: return null
    return MergePlan(
        ok = map["ok"].asBoolean() ?: false,
        problems = map["problems"].asStringList(),
        warnings = map["warnings"].asStringList(),
        orderBy = map["order_by"].asString(),
        output = map["output"].asString(),
        outputName = map["output_name"].asString(),
        totalSize = map["total_size"].asLongOrNull(),
        parts = (map["parts"] as? List<*>)?.mapNotNull { parsePart(it) }.orEmpty(),
    )
}

fun parseMergeCandidates(raw: Any?): MergeCandidatesResult {
    val root = requireRoot(raw)
    return MergeCandidatesResult(
        code = root["code"].asString(),
        candidates = (root["candidates"] as? List<*>)?.mapNotNull { parseCandidate(it) }.orEmpty(),
        suggestedSceneIds = root["suggested_scene_ids"].asStringList(),
        plan = parsePlanOrNull(root["plan"]),
        message = root["message"].asString(),
    )
}

fun parseMergePlan(raw: Any?): MergePlan = parsePlanOrNull(requireRoot(raw))!!

fun parseMergeStatus(raw: Any?): MergeStatusResult {
    val root = requireRoot(raw)
    return MergeStatusResult(
        key = root["key"].asString(),
        status = root["status"].asString()?.uppercase() ?: MergeStatusResult.STATUS_NONE,
        step = root["step"].asString(),
        message = root["message"].asString(),
        error = root["error"].asString(),
        problems = root["problems"].asStringList(),
        newSceneId = root["new_scene_id"].asString(),
        output = root["output"].asString(),
        subtitles = root["subtitles"].asStringList(),
        plan = parsePlanOrNull(root["plan"]),
    )
}
