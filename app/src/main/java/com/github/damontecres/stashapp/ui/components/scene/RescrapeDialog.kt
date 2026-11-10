package com.github.damontecres.stashapp.ui.components.scene

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.surfaceColorAtElevation
import com.github.damontecres.stashapp.R
import com.github.damontecres.stashapp.ui.compat.Button
import com.github.damontecres.stashapp.ui.compat.ListItem
import com.github.damontecres.stashapp.ui.showShort
import com.github.damontecres.stashapp.util.plugin.RescrapeCandidate
import com.github.damontecres.stashapp.util.plugin.RescrapeCandidatesResult
import kotlinx.coroutines.delay

@Composable
fun RescrapeDialog(
    state: RescrapeState,
    onSelect: (url: String) -> Unit,
    onDismiss: () -> Unit,
    onManualCode: () -> Unit,
) {
    when (state) {
        RescrapeState.Idle -> {}

        RescrapeState.Loading -> RescrapeProgressDialog(R.string.rescrape_loading, onDismiss)

        // 寫入中不允許取消：伺服器可能已經在改資料，中斷只會讓頁面顯示舊資料
        is RescrapeState.Applying -> RescrapeProgressDialog(R.string.rescrape_applying, null)

        is RescrapeState.ShowCandidates ->
            RescrapeCandidatesDialog(state.result, null, onSelect, onDismiss, onManualCode)

        is RescrapeState.Error -> {
            LaunchedEffect(state) {
                showShort(state.message)
            }
            if (state.previous != null) {
                RescrapeCandidatesDialog(state.previous, state.message, onSelect, onDismiss, onManualCode)
            } else {
                RescrapeErrorDialog(state, onDismiss, onManualCode)
            }
        }
    }
}

/** Error without a previous result: nothing to pick from, but a different 番號 can be tried */
@Composable
private fun RescrapeErrorDialog(
    state: RescrapeState.Error,
    onDismiss: () -> Unit,
    onManualCode: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(100)
        runCatching { focusRequester.requestFocus() }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier =
                Modifier
                    .width(720.dp)
                    .background(
                        MaterialTheme.colorScheme.surfaceColorAtElevation(3.dp),
                        shape = RoundedCornerShape(16.dp),
                    ).padding(24.dp),
        ) {
            Text(
                text =
                    state.manualCode?.let { stringResource(R.string.rescrape_title, it) }
                        ?: stringResource(R.string.rescrape_action),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = state.message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onManualCode,
                    modifier = Modifier.focusRequester(focusRequester),
                ) {
                    Text(text = stringResource(R.string.rescrape_manual_code_button))
                }
                Button(onClick = onDismiss) {
                    Text(text = stringResource(R.string.rescrape_cancel))
                }
            }
        }
    }
}

@Composable
private fun RescrapeProgressDialog(
    messageRes: Int,
    onDismiss: (() -> Unit)?,
) {
    Dialog(
        onDismissRequest = { onDismiss?.invoke() },
        properties =
            DialogProperties(
                dismissOnBackPress = onDismiss != null,
                dismissOnClickOutside = onDismiss != null,
            ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier =
                Modifier
                    .background(
                        MaterialTheme.colorScheme.surfaceColorAtElevation(3.dp),
                        shape = RoundedCornerShape(16.dp),
                    ).padding(24.dp),
        ) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.border)
            Text(
                text = stringResource(messageRes),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun headlineFor(
    result: RescrapeCandidatesResult,
    errorMessage: String?,
): String {
    val recommended = result.recommendedCandidate
    return when {
        errorMessage != null -> errorMessage
        result.error != null && result.ok == false -> result.error
        result.state == "none" || result.candidates.isEmpty() ->
            if (result.manualCode != null) {
                stringResource(R.string.rescrape_none_for_code, result.manualCode)
            } else if (result.fileCode == null) {
                stringResource(R.string.rescrape_no_code)
            } else {
                stringResource(R.string.rescrape_none)
            }
        result.state == "ambiguous" -> stringResource(R.string.rescrape_ambiguous)
        // 已經是正確的那部（或推薦的就是目前這部）：不要寫「建議改成」
        result.status == "OK" || recommended?.current == true -> stringResource(R.string.rescrape_looks_ok)
        recommended != null -> {
            val extra = listOfNotNull(recommended.date, recommended.studio).joinToString("・")
            val name = recommended.title.orEmpty()
            stringResource(
                R.string.rescrape_suggest,
                if (extra.isNotBlank()) "$name（$extra）" else name,
            )
        }
        else -> stringResource(R.string.rescrape_pick)
    }
}

@Composable
private fun RescrapeCandidatesDialog(
    result: RescrapeCandidatesResult,
    errorMessage: String?,
    onSelect: (url: String) -> Unit,
    onDismiss: () -> Unit,
    onManualCode: () -> Unit,
) {
    val candidates = result.candidates
    val initialIndex =
        candidates.indexOfFirst { it.url == result.recommended }.coerceAtLeast(0)
    val focusRequester = remember { FocusRequester() }
    val headline = headlineFor(result, errorMessage)
    val title =
        (result.manualCode ?: result.fileCode)?.let { stringResource(R.string.rescrape_title, it) }
            ?: stringResource(R.string.rescrape_action)

    LaunchedEffect(Unit) {
        delay(100)
        runCatching { focusRequester.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier =
                Modifier
                    .width(720.dp)
                    .background(
                        MaterialTheme.colorScheme.surfaceColorAtElevation(3.dp),
                        shape = RoundedCornerShape(16.dp),
                    ).padding(24.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = headline,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (candidates.isEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onManualCode,
                        modifier = Modifier.focusRequester(focusRequester),
                    ) {
                        Text(text = stringResource(R.string.rescrape_manual_code_button))
                    }
                    Button(onClick = onDismiss) {
                        Text(text = stringResource(R.string.rescrape_cancel))
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth().height(340.dp),
                ) {
                    itemsIndexed(candidates, key = { index, c -> "$index-${c.url}" }) { index, candidate ->
                        CandidateRow(
                            candidate = candidate,
                            isRecommended = candidate.url == result.recommended,
                            onClick = { onSelect(candidate.url) },
                            modifier =
                                if (index == initialIndex) {
                                    Modifier.focusRequester(focusRequester)
                                } else {
                                    Modifier
                                },
                        )
                    }
                    item(key = "manual-code") {
                        ListItem(
                            selected = false,
                            onClick = onManualCode,
                            headlineContent = {
                                Text(text = stringResource(R.string.rescrape_manual_code_button))
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CandidateRow(
    candidate: RescrapeCandidate,
    isRecommended: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val tags =
        listOfNotNull(
            candidate.source,
            if (isRecommended) context.getString(R.string.rescrape_recommended) else null,
            if (candidate.current) context.getString(R.string.rescrape_current) else null,
        ).joinToString(" ・ ")
    val details =
        listOfNotNull(
            candidate.date,
            candidate.studio,
            candidate.performers.joinToString("、").ifBlank { null },
        ).joinToString("・")
    ListItem(
        selected = false,
        onClick = onClick,
        headlineContent = {
            Text(
                text = candidate.title ?: candidate.url,
                maxLines = 2,
            )
        },
        overlineContent = if (tags.isNotBlank()) ({ Text(text = tags) }) else null,
        supportingContent = if (details.isNotBlank()) ({ Text(text = details, maxLines = 2) }) else null,
        modifier = modifier,
    )
}
