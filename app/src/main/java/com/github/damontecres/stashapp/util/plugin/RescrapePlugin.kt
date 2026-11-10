package com.github.damontecres.stashapp.util.plugin

const val RESCRAPE_PLUGIN_ID = "rescrape"

data class RescrapeCandidate(
    val source: String?,
    val title: String?,
    val code: String?,
    val date: String?,
    val studio: String?,
    val performers: List<String>,
    val url: String,
    val score: Double,
    val current: Boolean,
)

data class RescrapeCandidatesResult(
    val fileCode: String?,
    /** Echo of the hand-typed code; null when the plugin is too old to support it */
    val manualCode: String?,
    val status: String?,
    val state: String?,
    val recommended: String?,
    val candidates: List<RescrapeCandidate>,
    /** Present (usually false) when the plugin returned a business-level refusal */
    val ok: Boolean?,
    val error: String?,
) {
    val recommendedCandidate: RescrapeCandidate?
        get() = recommended?.let { r -> candidates.firstOrNull { it.url == r } }
}

data class RescrapeApplyResult(
    val ok: Boolean,
    val error: String?,
    val appliedTitle: String?,
)

private fun Any?.asMap(): Map<*, *>? = this as? Map<*, *>

private fun Any?.asString(): String? =
    when (this) {
        null -> null
        is String -> this.ifBlank { null }
        is Number, is Boolean -> toString()
        else -> null
    }

private fun Any?.asDouble(): Double =
    when (this) {
        is Number -> toDouble()
        is String -> toDoubleOrNull() ?: 0.0
        else -> 0.0
    }

private fun Any?.asBoolean(): Boolean? =
    when (this) {
        is Boolean -> this
        is String -> lowercase().toBooleanStrictOrNull()
        is Number -> toInt() != 0
        else -> null
    }

private fun parseCandidate(raw: Any?): RescrapeCandidate? {
    val map = raw.asMap() ?: return null
    val url = map["url"].asString() ?: return null
    val performers =
        (map["performers"] as? List<*>)
            ?.mapNotNull { it.asString() }
            .orEmpty()
    return RescrapeCandidate(
        source = map["source"].asString(),
        title = map["title"].asString(),
        code = map["code"].asString(),
        date = map["date"].asString(),
        studio = map["studio"].asString(),
        performers = performers,
        url = url,
        score = map["score"].asDouble(),
        current = map["current"].asBoolean() ?: false,
    )
}

private fun requireRoot(raw: Any?): Map<*, *> =
    raw as? Map<*, *>
        ?: throw IllegalArgumentException(
            "Unexpected rescrape plugin response, expected an object but got ${raw?.let { it::class.simpleName } ?: "null"}",
        )

fun parseRescrapeCandidates(raw: Any?): RescrapeCandidatesResult {
    val root = requireRoot(raw)
    val candidates =
        (root["candidates"] as? List<*>)
            ?.mapNotNull { parseCandidate(it) }
            // sortedByDescending is stable
            ?.sortedByDescending { it.score }
            .orEmpty()
    return RescrapeCandidatesResult(
        fileCode = root["file_code"].asString(),
        manualCode = root["manual_code"].asString(),
        status = root["status"].asString(),
        state = root["state"].asString(),
        recommended = root["recommended"].asString(),
        candidates = candidates,
        ok = root["ok"].asBoolean(),
        error = root["error"].asString(),
    )
}

fun parseRescrapeApply(raw: Any?): RescrapeApplyResult {
    val root = requireRoot(raw)
    val ok = root["ok"].asBoolean() ?: false
    val applied = root["applied"].asMap()
    return RescrapeApplyResult(
        ok = ok,
        error = root["error"].asString(),
        appliedTitle = applied?.get("title").asString(),
    )
}
