package com.github.damontecres.stashapp.ui.pages

import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.surfaceColorAtElevation
import com.apollographql.apollo.api.Optional
import com.github.damontecres.stashapp.R
import com.github.damontecres.stashapp.SearchForFragment
import com.github.damontecres.stashapp.SearchForFragment.Companion.DATA_TYPE_SUGGESTIONS
import com.github.damontecres.stashapp.StashApplication
import com.github.damontecres.stashapp.api.fragment.PerformerData
import com.github.damontecres.stashapp.api.fragment.StashData
import com.github.damontecres.stashapp.api.fragment.StudioData
import com.github.damontecres.stashapp.api.fragment.TagData
import com.github.damontecres.stashapp.api.type.CriterionModifier
import com.github.damontecres.stashapp.api.type.FindFilterType
import com.github.damontecres.stashapp.api.type.GalleryFilterType
import com.github.damontecres.stashapp.api.type.GroupCreateInput
import com.github.damontecres.stashapp.api.type.IntCriterionInput
import com.github.damontecres.stashapp.api.type.PerformerCreateInput
import com.github.damontecres.stashapp.api.type.PerformerFilterType
import com.github.damontecres.stashapp.api.type.SortDirectionEnum
import com.github.damontecres.stashapp.api.type.StringCriterionInput
import com.github.damontecres.stashapp.api.type.TagCreateInput
import com.github.damontecres.stashapp.data.DataType
import com.github.damontecres.stashapp.data.SortOption
import com.github.damontecres.stashapp.data.StashFindFilter
import com.github.damontecres.stashapp.data.room.RecentSearchItem
import com.github.damontecres.stashapp.navigation.FilterAndPosition
import com.github.damontecres.stashapp.suppliers.FilterArgs
import com.github.damontecres.stashapp.ui.ComposeUiConfig
import com.github.damontecres.stashapp.ui.LocalGlobalContext
import com.github.damontecres.stashapp.ui.Material3AppTheme
import com.github.damontecres.stashapp.ui.cards.StashCard
import com.github.damontecres.stashapp.ui.components.ItemsRow
import com.github.damontecres.stashapp.ui.components.SearchEditTextBox
import com.github.damontecres.stashapp.util.CreateNew
import com.github.damontecres.stashapp.util.LoggingCoroutineExceptionHandler
import com.github.damontecres.stashapp.util.MutationEngine
import com.github.damontecres.stashapp.util.QueryEngine
import com.github.damontecres.stashapp.util.StashCoroutineExceptionHandler
import com.github.damontecres.stashapp.util.StashServer
import com.github.damontecres.stashapp.util.isNotNullOrBlank
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "SearchForPage"

/** Start loading the next batch when the focused card is within this many items of the end of the row. */
private const val LOAD_MORE_THRESHOLD = 5

private class Batch(
    val items: List<StashData>,
    val exhausted: Boolean,
)

/**
 * A row that grows batch by batch. [fetch] must only advance its own paging state when it returns normally,
 * so that a failed call can simply be retried. [loading] is set on the calling (main) thread before launching,
 * which guarantees at most one [fetch] at a time.
 */
private class PagedItems(
    private val fetch: suspend () -> Batch,
) {
    var items by mutableStateOf<List<StashData>>(listOf())
        private set
    @Volatile private var exhausted = false

    @Volatile private var loading = false

    @Volatile private var failedAt = Int.MIN_VALUE
    private val seen = HashSet<String>()

    fun onFocus(
        index: Int,
        scope: CoroutineScope,
    ) {
        // After a failure wait until focus moves to another card before trying again
        if (index != failedAt && index >= items.size - LOAD_MORE_THRESHOLD) {
            load(scope, index)
        }
    }

    fun load(
        scope: CoroutineScope,
        focusIndex: Int = -1,
    ) {
        if (loading || exhausted) return
        loading = true
        scope.launch(Dispatchers.IO) {
            try {
                while (true) {
                    val batch = fetch()
                    // Keys in the LazyRow are item ids, so never append an id that is already there
                    val new = batch.items.filter { seen.add(it.id) }
                    if (new.isNotEmpty()) items = items + new
                    if (batch.exhausted) {
                        exhausted = true
                        break
                    }
                    if (new.isNotEmpty()) break
                }
                failedAt = Int.MIN_VALUE
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                Log.w(TAG, "Failed to load more items", ex)
                failedAt = focusIndex
            } finally {
                loading = false
            }
        }
    }
}

/**
 * Performers by rating desc, then scene count desc, then the server's (name) order.
 * The server only takes one sort key, so each rating level is paged by scene count separately.
 */
private class SuggestedPerformerLoader(
    private val queryEngine: QueryEngine,
    private val perPage: Int,
) {
    private sealed interface Step {
        data class Rated(
            val below: Int?,
        ) : Step

        data class Tier(
            val rating: Int,
            val page: Int,
        ) : Step

        data class Unrated(
            val page: Int,
        ) : Step

        data object Done : Step
    }

    private var step: Step = Step.Rated(null)

    // Items from steps that already succeeded in a batch that later failed
    private val buffer = mutableListOf<PerformerData>()

    val isDone: Boolean get() = step == Step.Done

    suspend fun nextBatch(): List<PerformerData> {
        while (buffer.size < perPage && step != Step.Done) {
            val (items, next) = runStep(step)
            buffer += items
            step = next
        }
        return buffer.toList().also { buffer.clear() }
    }

    private suspend fun query(
        sort: String,
        page: Int,
        rating: IntCriterionInput,
    ): List<PerformerData> =
        queryEngine.findPerformers(
            FindFilterType(
                direction = Optional.present(SortDirectionEnum.DESC),
                per_page = Optional.present(perPage),
                page = Optional.present(page),
                sort = Optional.present(sort),
            ),
            PerformerFilterType(rating100 = Optional.present(rating)),
        )

    private suspend fun runStep(step: Step): Pair<List<PerformerData>, Step> =
        when (step) {
            is Step.Rated -> {
                val rating =
                    if (step.below == null) {
                        IntCriterionInput(value = 0, modifier = CriterionModifier.NOT_NULL)
                    } else {
                        IntCriterionInput(value = step.below, modifier = CriterionModifier.LESS_THAN)
                    }
                val page = query(SortOption.Rating.key, 1, rating)
                val order =
                    compareByDescending<PerformerData> { it.rating100 ?: -1 }
                        .thenByDescending { it.scene_count }
                if (page.isEmpty()) {
                    Pair(listOf(), Step.Unrated(1))
                } else if (page.size < perPage) {
                    Pair(page.sortedWith(order), Step.Unrated(1))
                } else {
                    val cutoff = page.last().rating100 ?: 0
                    Pair(
                        page.filter { (it.rating100 ?: 0) > cutoff }.sortedWith(order),
                        Step.Tier(cutoff, 1),
                    )
                }
            }

            is Step.Tier -> {
                val items =
                    query(
                        SortOption.ScenesCount.key,
                        step.page,
                        IntCriterionInput(value = step.rating, modifier = CriterionModifier.EQUALS),
                    )
                Pair(
                    items,
                    if (items.size < perPage) Step.Rated(step.rating) else Step.Tier(step.rating, step.page + 1),
                )
            }

            is Step.Unrated -> {
                val items =
                    query(
                        SortOption.ScenesCount.key,
                        step.page,
                        IntCriterionInput(value = 0, modifier = CriterionModifier.IS_NULL),
                    )
                Pair(items, if (items.size < perPage) Step.Done else Step.Unrated(step.page + 1))
            }

            Step.Done -> {
                Pair(listOf(), Step.Done)
            }
        }
}

private val StashData.isFavorite: Boolean
    get() =
        when (this) {
            is PerformerData -> favorite
            is TagData -> favorite
            is StudioData -> favorite
            else -> false
        }

sealed interface SearchState {
    data object NoQuery : SearchState

    data object Pending : SearchState

    data object NoResults : SearchState

    data class Success(
        val items: List<Any>,
    ) : SearchState
}

@Composable
fun SearchForDialog(
    show: Boolean,
    dataType: DataType,
    onItemClick: (StashData) -> Unit,
    onDismissRequest: () -> Unit,
    uiConfig: ComposeUiConfig,
    dialogTitle: String? = null,
    dismissOnClick: Boolean = true,
    showSuggestions: Boolean = true,
    showRecent: Boolean = true,
    allowCreate: Boolean = true,
    startingSearchQuery: String = "",
) {
    if (show) {
        Material3AppTheme {
            val server = LocalGlobalContext.current.server
            Dialog(
                onDismissRequest = onDismissRequest,
                properties =
                    DialogProperties(
                        usePlatformDefaultWidth = false,
                    ),
            ) {
                val elevatedContainerColor = MaterialTheme.colorScheme.surfaceColorAtElevation(3.dp)
                val color = MaterialTheme.colorScheme.secondaryContainer
                Box(
                    Modifier
                        .fillMaxSize(.9f)
                        .graphicsLayer {
                            this.clip = true
                            this.shape = RoundedCornerShape(28.0.dp)
                        }
                        // .drawBehind { drawRect(color = color) }
                        .background(elevatedContainerColor)
                        .padding(PaddingValues(12.dp)),
                    propagateMinConstraints = true,
                ) {
                    SearchForPage(
                        server = server,
                        title = dialogTitle ?: ("Add " + stringResource(dataType.stringId)),
                        searchId = 0,
                        dataType = dataType,
                        itemOnClick = { id, item ->
                            if (dismissOnClick) {
                                onDismissRequest.invoke()
                            }
                            onItemClick.invoke(item)
                        },
                        uiConfig = uiConfig,
                        modifier = Modifier.fillMaxSize(),
                        showSuggestions = showSuggestions,
                        showRecent = showRecent,
                        allowCreate = allowCreate,
                        startingSearchQuery = startingSearchQuery,
                    )
                }
            }
        }
    }
}

@Composable
fun SearchForPage(
    server: StashServer,
    title: String?,
    searchId: Long,
    dataType: DataType,
    itemOnClick: (Long, StashData) -> Unit,
    uiConfig: ComposeUiConfig,
    modifier: Modifier = Modifier,
    showSuggestions: Boolean = true,
    showRecent: Boolean = true,
    allowCreate: Boolean = true,
    startingSearchQuery: String = "",
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val queryEngine = QueryEngine(server)

    val searchDelay = uiConfig.preferences.searchPreferences.searchDelayMs
    val perPage = uiConfig.preferences.searchPreferences.maxResults

    var searchQuery by remember { mutableStateOf(startingSearchQuery) }

    var results by remember { mutableStateOf<SearchState>(SearchState.NoQuery) }

    val itemOnClickWrapper =
        { item: Any, _: FilterAndPosition? ->
            if (item is StashData) {
                if (dataType in DATA_TYPE_SUGGESTIONS) {
                    scope.launch(Dispatchers.IO + StashCoroutineExceptionHandler()) {
                        StashApplication
                            .getDatabase()
                            .recentSearchItemsDao()
                            .insert(RecentSearchItem(server.url, item.id, dataType))
                    }
                }
                itemOnClick.invoke(searchId, item)
            } else if (item is CreateNew) {
                scope.launch(Dispatchers.Main + StashCoroutineExceptionHandler()) {
                    val newItem = handleCreate(context, server, item.dataType, item.name)
                    if (newItem != null) {
                        withContext(Dispatchers.IO) {
                            StashApplication
                                .getDatabase()
                                .recentSearchItemsDao()
                                .insert(RecentSearchItem(server.url, newItem.id, dataType))
                        }
                        itemOnClick.invoke(searchId, newItem)
                    }
                }
            }
        }

    var job: Job? = null

    fun search(query: String) {
        job?.cancel()
        if (query.isNotNullOrBlank()) {
            job =
                scope.launch(LoggingCoroutineExceptionHandler(server, scope)) {
                    delay(searchDelay)
                    results = SearchState.Pending
                    Log.v(TAG, "Starting search")
                    // per_page = -1 returns every match; favorites first, otherwise keep the server's order
                    val items =
                        queryEngine
                            .find(
                                dataType,
                                FindFilterType(
                                    q = Optional.present(query),
                                    per_page = Optional.present(-1),
                                ),
                            ).sortedByDescending { it.isFavorite }
                    results =
                        if (items.isEmpty()) {
                            SearchState.NoResults
                        } else {
                            SearchState.Success(
                                if (allowCreate &&
                                    uiConfig.readOnlyModeDisabled &&
                                    SearchForFragment.allowCreate(
                                        dataType,
                                        query,
                                        items,
                                    )
                                ) {
                                    val mutableItems = (items as List<Any>).toMutableList()
                                    mutableItems.add(CreateNew(dataType, query))
                                    mutableItems
                                } else {
                                    items
                                },
                            )
                        }
                }
        } else {
            Log.v(TAG, "Query is empty")
            results = SearchState.NoQuery
        }
    }

    val recentRow =
        remember {
            // Offset into the DAO's most-recent list. Rows deleted below shift later rows up, so they don't count.
            var offset = 0
            PagedItems {
                val dao = StashApplication.getDatabase().recentSearchItemsDao()
                val mostRecentIds =
                    dao
                        .getMostRecentPage(perPage, offset, server.url, dataType)
                        .map { it.id }
                        .toMutableList()
                val consumed = mostRecentIds.size
                val order = mostRecentIds.withIndex().associate { it.value to it.index }
                var deleted = 0
                var found: List<StashData>? = null
                // A recent item may have been deleted on the server, which fails the whole query.
                // Drop the missing id and retry instead.
                var attempts = 0
                while (found == null && mostRecentIds.isNotEmpty() && attempts++ < 25) {
                    try {
                        found =
                            when (dataType) {
                                DataType.PERFORMER -> queryEngine.findPerformers(performerIds = mostRecentIds)
                                DataType.TAG -> queryEngine.getTags(mostRecentIds)
                                DataType.STUDIO -> queryEngine.findStudios(studioIds = mostRecentIds)
                                DataType.GALLERY -> queryEngine.findGalleries(galleryIds = mostRecentIds)
                                DataType.GROUP -> queryEngine.findGroups(groupIds = mostRecentIds)
                                else -> listOf()
                            }.sortedBy { order[it.id] ?: Int.MAX_VALUE }
                    } catch (ex: CancellationException) {
                        throw ex
                    } catch (ex: Exception) {
                        val missingId =
                            Regex("with id (\\d+) not found")
                                .find(ex.message.orEmpty())
                                ?.groupValues
                                ?.get(1)
                        if (missingId == null || !mostRecentIds.remove(missingId)) throw ex
                        Log.i(TAG, "Deleting missing recent item $dataType id=$missingId")
                        dao.delete(RecentSearchItem(server.url, missingId, dataType))
                        deleted++
                    }
                }
                if (found == null && mostRecentIds.isNotEmpty()) {
                    throw IllegalStateException("Too many missing recent $dataType items")
                }
                // Deleted rows are gone from the table, so only the surviving ones move the offset
                offset += consumed - deleted
                Batch(found.orEmpty(), consumed < perPage)
            }
        }
    val recent = recentRow.items

    val suggestionsRow =
        remember {
            val sortBy =
                when (dataType) {
                    DataType.GALLERY -> SortOption.ImagesCount
                    else -> SortOption.ScenesCount
                }
            val performerLoader =
                if (dataType == DataType.PERFORMER) SuggestedPerformerLoader(queryEngine, perPage) else null
            var page = 1
            PagedItems {
                if (performerLoader != null) {
                    val items = performerLoader.nextBatch()
                    Batch(items, performerLoader.isDone)
                } else {
                    val filter =
                        FindFilterType(
                            direction = Optional.present(SortDirectionEnum.DESC),
                            per_page = Optional.present(perPage),
                            page = Optional.present(page),
                            sort = Optional.present(sortBy.key),
                        )
                    val items =
                        when (dataType) {
                            DataType.GALLERY -> {
                                // Cannot add an image to a zip/folder gallery, so exclude them
                                queryEngine.findGalleries(
                                    filter,
                                    GalleryFilterType(
                                        path =
                                            Optional.present(
                                                StringCriterionInput(
                                                    value = "",
                                                    modifier = CriterionModifier.IS_NULL,
                                                ),
                                            ),
                                    ),
                                )
                            }

                            else -> {
                                queryEngine.find(dataType, filter)
                            }
                        }
                    page++
                    Batch(items, items.size < perPage)
                }
            }
        }
    val suggestions = suggestionsRow.items

    if (showRecent) {
        LaunchedEffect(Unit) { recentRow.load(scope) }
    }

    if (showSuggestions && dataType in DATA_TYPE_SUGGESTIONS) {
        LaunchedEffect(Unit) { suggestionsRow.load(scope) }
    }

    LaunchedEffect(startingSearchQuery) {
        search(startingSearchQuery)
    }

    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (title != null) {
            item(key = "title") {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        item(key = "search") {
            SearchEditTextBox(
                value = searchQuery,
                onValueChange = { newQuery ->
                    searchQuery = newQuery
                    search(newQuery)
                },
                onSearchClick = { search(searchQuery) },
            )
        }

        val startPadding = 8.dp
        val bottomPadding = 8.dp

        item(key = "results") {
            when (val result = results) {
                is SearchState.NoQuery -> {
                    Text(
                        text = stringResource(R.string.waiting_for_query),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                SearchState.Pending -> {
                    Text(
                        text = stringResource(R.string.searching),
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                SearchState.NoResults -> {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text(
                            text = stringResource(R.string.stashapp_studio_tagger_no_results_found),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (allowCreate &&
                            uiConfig.readOnlyModeDisabled &&
                            SearchForFragment.allowCreate(
                                dataType,
                                searchQuery,
                                listOf(),
                            )
                        ) {
                            StashCard(
                                uiConfig = uiConfig,
                                item = CreateNew(dataType, searchQuery),
                                itemOnClick = { itemOnClickWrapper.invoke(it, null) },
                                longClicker = { _, _ -> },
                                getFilterAndPosition = null,
                            )
                        }
                    }
                }

                is SearchState.Success -> {
                    SearchItemsRow(
                        title = stringResource(R.string.results),
                        items = result.items,
                        uiConfig = uiConfig,
                        itemOnClick = itemOnClickWrapper,
                        longClicker = { _, _ -> },
                        filterArgs =
                            FilterArgs(
                                dataType = dataType,
                                findFilter =
                                    StashFindFilter(
                                        q = searchQuery,
                                        sortAndDirection = dataType.defaultSort,
                                    ),
                            ),
                        modifier = Modifier.padding(start = startPadding, bottom = bottomPadding),
                    )
                }
            }
        }
        if (recent.isNotEmpty()) {
            item(key = "recent") {
                ItemsRow(
                    title =
                        stringResource(
                            R.string.format_recently_used,
                            context.getString(dataType.pluralStringId).lowercase(),
                        ),
                    items = recent,
                    uiConfig = uiConfig,
                    itemOnClick = itemOnClickWrapper,
                    longClicker = { _, _ -> },
                    cardOnFocus = { focused, index -> if (focused) recentRow.onFocus(index, scope) },
                    modifier = Modifier.padding(start = startPadding, bottom = bottomPadding),
                )
            }
        }
        if (suggestions.isNotEmpty()) {
            item(key = "suggestions") {
                ItemsRow(
                    title = stringResource(R.string.suggestions),
                    items = suggestions,
                    uiConfig = uiConfig,
                    itemOnClick = itemOnClickWrapper,
                    longClicker = { _, _ -> },
                    cardOnFocus = { focused, index -> if (focused) suggestionsRow.onFocus(index, scope) },
                    modifier = Modifier.padding(start = startPadding, bottom = bottomPadding),
                )
            }
        }
    }
}

suspend fun handleCreate(
    context: Context,
    server: StashServer,
    dataType: DataType,
    query: String?,
): StashData? {
    if (query.isNotNullOrBlank()) {
        val name = query.replaceFirstChar(Char::titlecase)
        val mutationEngine = MutationEngine(server)
        val item =
            when (dataType) {
                DataType.TAG -> {
                    mutationEngine.createTag(TagCreateInput(name = name))
                }

                DataType.PERFORMER -> {
                    mutationEngine.createPerformer(PerformerCreateInput(name = name))
                }

                DataType.GROUP -> {
                    mutationEngine.createGroup(GroupCreateInput(name = name))
                }

                DataType.STUDIO -> {
                    mutationEngine.createStudio(name = name)
                }

                else -> {
                    throw IllegalArgumentException("Unsupported datatype $dataType")
                }
            }
        if (item != null) {
            Toast
                .makeText(
                    context,
                    "Created new ${context.getString(dataType.stringId)}: $name",
                    Toast.LENGTH_LONG,
                ).show()
        }
        return item
    } else {
        return null
    }
}
