package com.github.damontecres.stashapp.ui.components.scene

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.surfaceColorAtElevation
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.transformations
import com.github.damontecres.stashapp.R
import com.github.damontecres.stashapp.ui.compat.Button
import com.github.damontecres.stashapp.ui.compat.ListItem
import com.github.damontecres.stashapp.ui.util.CoilPreviewTransformation
import com.github.damontecres.stashapp.util.plugin.MergeCandidate
import com.github.damontecres.stashapp.util.plugin.MergePlan
import com.github.damontecres.stashapp.util.plugin.MergeStatusResult
import kotlinx.coroutines.delay

/**
 * "合併分集…" flow for the merge_scenes plugin: pick parts → check → merge → poll status.
 * Follows the same dialog and focus conventions as [RescrapeDialog].
 */
@Composable
fun MergeScenesDialog(
    state: MergeState,
    previews: Map<String, MergePreview>,
    onToggle: (sceneId: String) -> Unit,
    onConfirm: () -> Unit,
    onForceConfirm: () -> Unit,
    onForceDismiss: () -> Unit,
    onGoToScene: (sceneId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    when (state) {
        MergeState.Idle -> {}

        MergeState.Loading -> MergeProgressDialog(stringResource(R.string.merge_loading), null, onDismiss, null)

        is MergeState.Selecting -> {
            MergeSelectDialog(state, previews, onToggle, onConfirm, onGoToScene, onDismiss)
            if (state.forcePrompt) {
                MergeForceDialog(state, onForceConfirm, onGoToScene, onForceDismiss)
            }
        }

        is MergeState.Running ->
            MergeProgressDialog(
                title =
                    if (state.status == MergeStatusResult.STATUS_QUEUED) {
                        stringResource(R.string.merge_queued)
                    } else {
                        stringResource(R.string.merge_running)
                    },
                detail = listOfNotNull(state.step, state.outputName).joinToString("\n").ifBlank { null },
                onDismiss = onDismiss,
                dismissLabel = stringResource(R.string.merge_background),
            )

        is MergeState.Success -> MergeResultDialog(state, onGoToScene, onDismiss)

        is MergeState.Failed ->
            MergeMessageDialog(
                title = stringResource(R.string.merge_failed),
                lines = listOf(state.message),
                onDismiss = onDismiss,
            )
    }
}

@Composable
private fun DialogSurface(
    width: Int,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier =
                Modifier
                    .width(width.dp)
                    .background(
                        MaterialTheme.colorScheme.surfaceColorAtElevation(3.dp),
                        shape = RoundedCornerShape(16.dp),
                    ).padding(24.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun rememberInitialFocus(): FocusRequester {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(100)
        runCatching { focusRequester.requestFocus() }
    }
    return focusRequester
}

@Composable
private fun DialogTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun BodyText(
    text: String,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    maxLines: Int = Int.MAX_VALUE,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Spinner + text; [onDismiss] null means it cannot be closed */
@Composable
private fun MergeProgressDialog(
    title: String,
    detail: String?,
    onDismiss: () -> Unit,
    dismissLabel: String?,
) {
    val focusRequester = if (dismissLabel != null) rememberInitialFocus() else null
    DialogSurface(width = 640, onDismiss = onDismiss) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.border)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                detail?.let { BodyText(it, maxLines = 4) }
            }
        }
        if (dismissLabel != null && focusRequester != null) {
            Button(onClick = onDismiss, modifier = Modifier.focusRequester(focusRequester)) {
                Text(text = dismissLabel)
            }
        }
    }
}

@Composable
private fun MergeMessageDialog(
    title: String,
    lines: List<String>,
    onDismiss: () -> Unit,
) {
    val focusRequester = rememberInitialFocus()
    DialogSurface(width = 720, onDismiss = onDismiss) {
        DialogTitle(title)
        lines.forEach { BodyText(it) }
        Button(onClick = onDismiss, modifier = Modifier.focusRequester(focusRequester)) {
            Text(text = stringResource(R.string.merge_close))
        }
    }
}

@Composable
private fun MergeResultDialog(
    state: MergeState.Success,
    onGoToScene: (sceneId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val focusRequester = rememberInitialFocus()
    DialogSurface(width = 720, onDismiss = onDismiss) {
        DialogTitle(stringResource(R.string.merge_done))
        state.outputName?.let { BodyText(stringResource(R.string.merge_done_details, it)) }
        if (state.subtitles.isNotEmpty()) {
            BodyText(stringResource(R.string.merge_subtitles, state.subtitles.joinToString("、")))
        }
        BodyText(stringResource(R.string.merge_tags_hint))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.newSceneId != null) {
                Button(
                    onClick = { onGoToScene(state.newSceneId) },
                    modifier = Modifier.focusRequester(focusRequester),
                ) {
                    Text(text = stringResource(R.string.merge_go_to_new))
                }
                Button(onClick = onDismiss) {
                    Text(text = stringResource(R.string.merge_close))
                }
            } else {
                Button(onClick = onDismiss, modifier = Modifier.focusRequester(focusRequester)) {
                    Text(text = stringResource(R.string.merge_close))
                }
            }
        }
    }
}

@Composable
private fun MergeSelectDialog(
    state: MergeState.Selecting,
    previews: Map<String, MergePreview>,
    onToggle: (sceneId: String) -> Unit,
    onConfirm: () -> Unit,
    onGoToScene: (sceneId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val candidates = state.result.candidates
    val focusRequester = rememberInitialFocus()
    val canMerge = state.plan?.ok == true && !state.checking && !state.submitting
    val title =
        state.result.code?.let { stringResource(R.string.merge_title, it) }
            ?: stringResource(R.string.merge_title_plain)

    DialogSurface(width = 900, onDismiss = onDismiss) {
        DialogTitle(title)
        BodyText(
            state.result.message
                ?: if (candidates.size < 2) {
                    stringResource(R.string.merge_no_candidates)
                } else {
                    stringResource(R.string.merge_pick_hint)
                },
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxWidth().height(360.dp),
        ) {
            LazyColumn(
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1.4f).fillMaxHeight(),
            ) {
                itemsIndexed(candidates, key = { _, c -> c.sceneId }) { index, candidate ->
                    MergeCandidateRow(
                        context = context,
                        candidate = candidate,
                        preview = previews[candidate.sceneId],
                        checked = candidate.sceneId in state.selected,
                        enabled = !state.submitting,
                        onClick = { onToggle(candidate.sceneId) },
                        modifier = if (index == 0) Modifier.focusRequester(focusRequester) else Modifier,
                    )
                }
            }
            // Not focusable: plan details are only read, the D-pad stays on the list and buttons
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
            ) {
                MergePlanSummary(context, state)
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onConfirm,
                enabled = canMerge,
            ) {
                Text(text = stringResource(R.string.merge_confirm))
            }
            if (state.existingSceneId != null) {
                Button(onClick = { onGoToScene(state.existingSceneId) }) {
                    Text(text = stringResource(R.string.merge_go_to_existing))
                }
            }
            Button(
                onClick = onDismiss,
                // With no candidates the list is empty and 合併 is disabled
                modifier = if (candidates.isEmpty()) Modifier.focusRequester(focusRequester) else Modifier,
            ) {
                Text(text = stringResource(R.string.merge_cancel))
            }
            if (state.checking || state.submitting) {
                Box(modifier = Modifier.padding(start = 8.dp)) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.border,
                        modifier = Modifier.size(24.dp),
                    )
                }
                BodyText(
                    stringResource(
                        if (state.submitting) R.string.merge_submitting else R.string.merge_checking,
                    ),
                )
            }
        }
    }
}

/** Asked before merging parts that were already merged: redo it with force, or back out */
@Composable
private fun MergeForceDialog(
    state: MergeState.Selecting,
    onForceConfirm: () -> Unit,
    onGoToScene: (sceneId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    // Cancel gets the focus, so a stray OK press does not start a second merge
    val focusRequester = rememberInitialFocus()
    val mergedParts =
        state.result.candidates
            .filter { it.sceneId in state.selected && it.alreadyMerged }
            .map { c ->
                c.part?.let { context.getString(R.string.merge_part, it) }
                    ?: (c.title ?: c.file ?: c.sceneId)
            }
    DialogSurface(width = 720, onDismiss = onDismiss) {
        DialogTitle(stringResource(R.string.merge_force_title))
        if (state.existingSceneId != null) {
            BodyText(stringResource(R.string.merge_force_existing, state.existingSceneId))
        }
        if (mergedParts.isNotEmpty()) {
            BodyText(stringResource(R.string.merge_force_parts, mergedParts.joinToString("、")))
        }
        BodyText(stringResource(R.string.merge_force_hint))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onForceConfirm) {
                Text(text = stringResource(R.string.merge_force_confirm))
            }
            if (state.existingSceneId != null) {
                Button(onClick = { onGoToScene(state.existingSceneId) }) {
                    Text(text = stringResource(R.string.merge_go_to_existing))
                }
            }
            Button(onClick = onDismiss, modifier = Modifier.focusRequester(focusRequester)) {
                Text(text = stringResource(R.string.merge_cancel))
            }
        }
    }
}

@Composable
private fun MergePlanSummary(
    context: Context,
    state: MergeState.Selecting,
) {
    val errorColor = MaterialTheme.colorScheme.error
    val plan: MergePlan? = state.plan
    when {
        state.selected.size < 2 -> BodyText(stringResource(R.string.merge_select_at_least_two))

        plan != null -> {
            plan.outputName?.let {
                Text(
                    text = stringResource(R.string.merge_output, it),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            BodyText(
                stringResource(
                    R.string.merge_total,
                    plan.parts.size,
                    formatDuration(plan.parts.sumOf { it.duration ?: 0.0 }),
                    plan.totalSize?.let { Formatter.formatFileSize(context, it) } ?: "?",
                ),
            )
            if (plan.orderBy == "given") {
                BodyText(stringResource(R.string.merge_order_given))
            }
            plan.parts.forEachIndexed { index, part ->
                val label =
                    part.part?.let { stringResource(R.string.merge_part, it) }
                        ?: "${index + 1}."
                val info = listOfNotNull(part.duration?.let { formatDuration(it) }, part.format).joinToString("・")
                BodyText("$label  $info", maxLines = 2)
            }
            if (plan.warnings.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.merge_warnings),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                plan.warnings.forEach { BodyText("• $it") }
            }
            if (!plan.ok && plan.problems.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.merge_problems),
                    style = MaterialTheme.typography.titleSmall,
                    color = errorColor,
                )
                plan.problems.forEach { BodyText("• $it", color = errorColor) }
            }
        }
    }
    state.error?.let { error ->
        error.lines().filter { it.isNotBlank() }.forEach { BodyText(it, color = errorColor) }
    }
}

@Composable
private fun MergeCandidateRow(
    context: Context,
    candidate: MergeCandidate,
    preview: MergePreview?,
    checked: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val overline =
        listOfNotNull(
            candidate.part?.let { context.getString(R.string.merge_part, it) }
                ?: context.getString(R.string.merge_part_unknown),
            if (candidate.isMerged) context.getString(R.string.merge_is_merged) else null,
            if (candidate.alreadyMerged) context.getString(R.string.merge_already_merged) else null,
        ).joinToString(" ・ ")
    val details =
        listOfNotNull(
            candidate.duration?.let { formatDuration(it) },
            candidate.height?.let { "${it}p" },
            listOfNotNull(candidate.videoCodec, candidate.audioCodec).joinToString("/").ifBlank { null },
            candidate.size?.let { Formatter.formatFileSize(context, it) },
        ).joinToString("・")
    ListItem(
        selected = checked,
        enabled = enabled,
        onClick = onClick,
        headlineContent = {
            Text(
                text = candidate.file ?: candidate.title ?: candidate.sceneId,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        overlineContent = { Text(text = overline) },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (details.isNotBlank()) Text(text = details, maxLines = 1)
                MergeOpeningFrames(preview)
            }
        },
        leadingContent = {
            if (checked) {
                Icon(imageVector = Icons.Default.Check, contentDescription = null)
            }
        },
        modifier = modifier,
    )
}

private val FRAME_HEIGHT = 63.dp

/** Sprite frames from the start of a part, so the parts can be ordered by eye */
@Composable
private fun MergeOpeningFrames(preview: MergePreview?) {
    val context = LocalContext.current
    val density = LocalDensity.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.height(FRAME_HEIGHT + 16.dp),
    ) {
        when {
            // Still loading
            preview == null -> {}

            preview.frames.isNotEmpty() ->
                preview.frames.forEach { sprite ->
                    val width = FRAME_HEIGHT * (sprite.w.toFloat() / sprite.h)
                    val widthPx = with(density) { width.roundToPx() }
                    val heightPx = with(density) { FRAME_HEIGHT.roundToPx() }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        AsyncImage(
                            model =
                                ImageRequest
                                    .Builder(context)
                                    .data(sprite.url)
                                    .memoryCachePolicy(CachePolicy.ENABLED)
                                    .transformations(CoilPreviewTransformation(sprite, widthPx, heightPx))
                                    .build(),
                            contentDescription = null,
                            contentScale = ContentScale.None,
                            modifier =
                                Modifier
                                    .width(width)
                                    .height(FRAME_HEIGHT)
                                    .background(Color.Black),
                        )
                        Text(
                            text = formatDuration(sprite.start.inWholeSeconds.toDouble()),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }

            preview.screenshotUrl != null ->
                AsyncImage(
                    model = preview.screenshotUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier =
                        Modifier
                            .width(FRAME_HEIGHT * 16 / 9)
                            .height(FRAME_HEIGHT)
                            .background(Color.Black),
                )
        }
    }
}

private fun formatDuration(seconds: Double): String {
    val total = seconds.toLong()
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
