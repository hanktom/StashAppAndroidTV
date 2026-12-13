package com.github.damontecres.stashapp.util

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.text.webvtt.WebvttParser
import com.github.damontecres.stashapp.ui.components.playback.SpriteData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import timber.log.Timber
import kotlin.time.Duration.Companion.microseconds

/**
 * Downloads a scene's `_thumbs.vtt` and returns the sprite cells it maps to (one per time range).
 * Returns an empty list when the scene has no generated sprites.
 */
@OptIn(UnstableApi::class)
suspend fun fetchSpriteData(
    server: StashServer,
    sceneId: String,
    vttUrl: String,
): List<SpriteData> =
    withContext(Dispatchers.Default) {
        val res =
            withContext(Dispatchers.IO) {
                server.okHttpClient
                    .newCall(
                        Request.Builder().url(vttUrl).build(),
                    ).execute()
            }
        if (res.isSuccessful) {
            res.body.use {
                it?.bytes()?.let {
                    try {
                        val baseUrl = StashClient.getServerRoot(server.url)
                        val regex = Regex("(\\w+\\.\\w+)#xywh=(\\d+),(\\d+),(\\d+),(\\d+)")
                        val spriteData = mutableListOf<SpriteData>()
                        WebvttParser().parse(it, SubtitleParser.OutputOptions.allCues()) {
                            val start = it.startTimeUs.microseconds
                            val end = it.endTimeUs.microseconds
                            it.cues.firstOrNull()?.text?.let { cue ->
                                val m = regex.matchEntire(cue)
                                if (m != null) {
                                    val url = "$baseUrl/scene/${m.groupValues[1]}"
                                    spriteData.add(
                                        SpriteData(
                                            start = start,
                                            end = end,
                                            url = url,
                                            x = m.groupValues[2].toInt(),
                                            y = m.groupValues[3].toInt(),
                                            w = m.groupValues[4].toInt(),
                                            h = m.groupValues[5].toInt(),
                                        ),
                                    )
                                }
                            }
                        }
                        return@withContext spriteData
                    } catch (ex: Exception) {
                        Timber.w(ex, "Error parsing sprites for %s", sceneId)
                        return@withContext emptyList()
                    }
                }
                emptyList()
            }
        } else {
            res.close()
            Timber.d("No sprites for %s", sceneId)
            emptyList()
        }
    }
