package com.github.damontecres.stashapp.ui.components.scene

import android.util.Log
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.apollographql.apollo.api.Query
import com.github.damontecres.stashapp.R
import com.github.damontecres.stashapp.StashApplication
import com.github.damontecres.stashapp.api.fragment.FullSceneData
import com.github.damontecres.stashapp.api.fragment.GalleryData
import com.github.damontecres.stashapp.api.fragment.GroupData
import com.github.damontecres.stashapp.api.fragment.MarkerData
import com.github.damontecres.stashapp.api.fragment.PerformerData
import com.github.damontecres.stashapp.api.fragment.SlimSceneData
import com.github.damontecres.stashapp.api.fragment.StudioData
import com.github.damontecres.stashapp.api.fragment.TagData
import com.github.damontecres.stashapp.data.OCounter
import com.github.damontecres.stashapp.suppliers.DataSupplierFactory
import com.github.damontecres.stashapp.suppliers.StashPagingSource
import com.github.damontecres.stashapp.ui.showAddGallery
import com.github.damontecres.stashapp.ui.showAddGroup
import com.github.damontecres.stashapp.ui.showAddMarker
import com.github.damontecres.stashapp.ui.showAddPerf
import com.github.damontecres.stashapp.ui.showAddTag
import com.github.damontecres.stashapp.ui.showSetStudio
import com.github.damontecres.stashapp.ui.showShort
import com.github.damontecres.stashapp.util.LoggingCoroutineExceptionHandler
import com.github.damontecres.stashapp.util.MutationEngine
import com.github.damontecres.stashapp.util.QueryEngine
import com.github.damontecres.stashapp.util.StashCoroutineExceptionHandler
import com.github.damontecres.stashapp.util.StashServer
import com.github.damontecres.stashapp.util.asMarkerData
import com.github.damontecres.stashapp.util.createSceneSuggestionFilter
import com.github.damontecres.stashapp.util.describeDeleteError
import com.github.damontecres.stashapp.util.showSetRatingToast
import com.github.damontecres.stashapp.ui.components.playback.SpriteData
import com.github.damontecres.stashapp.util.fetchSpriteData
import com.github.damontecres.stashapp.util.plugin.MergeCandidatesResult
import com.github.damontecres.stashapp.util.plugin.MergePlan
import com.github.damontecres.stashapp.util.plugin.MergeStatusResult
import com.github.damontecres.stashapp.util.plugin.RescrapeCandidatesResult
import com.github.damontecres.stashapp.util.toLongMilliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

class SceneDetailsViewModel(
    val server: StashServer,
    val sceneId: String,
    val pageSize: Int,
) : ViewModel() {
    private val queryEngine = QueryEngine(server)
    private val mutationEngine = MutationEngine(server)
    private val exceptionHandler =
        LoggingCoroutineExceptionHandler(
            server,
            viewModelScope,
            toastMessage = "Error updating scene",
        )

    private var scene: FullSceneData? = null

    val loadingState = MutableLiveData<SceneLoadingState>(SceneLoadingState.Loading)
    val tags = MutableLiveData<List<TagData>>(listOf())
    val performers = MutableLiveData<List<PerformerData>>(listOf())
    val galleries = MutableLiveData<List<GalleryData>>(listOf())
    val groups = MutableLiveData<List<GroupData>>(listOf())
    val markers = MutableLiveData<List<MarkerData>>(listOf())
    val studio = MutableLiveData<StudioData?>(null)
    val suggestions = MutableLiveData<List<SlimSceneData>>()

    val rescrapeState = MutableLiveData<RescrapeState>(RescrapeState.Idle)
    private var rescrapeJob: Job? = null

    /** Hand-typed 番號 of the current rescrape session, sent again when applying */
    private var rescrapeManualCode: String? = null

    val mergeState = MutableLiveData<MergeState>(MergeState.Idle)
    private var mergeJob: Job? = null
    private var mergeCheckJob: Job? = null

    /** Opening frames of each merge candidate, keyed by scene id; filled in after the candidates load */
    val mergePreviews = MutableLiveData<Map<String, MergePreview>>(emptyMap())
    private var mergePreviewJob: Job? = null

    val rating100 = MutableLiveData(0)
    val oCount = MutableLiveData(0)

    fun init(): SceneDetailsViewModel {
        viewModelScope.launch(StashCoroutineExceptionHandler(autoToast = true)) {
            try {
                val scene = queryEngine.getScene(sceneId)
                if (scene != null) {
                    rating100.value = scene.rating100 ?: 0
                    oCount.value = scene.o_counter ?: 0
                    tags.value = scene.tags.map { it.tagData }
                    groups.value = scene.groups.map { it.group.groupData }
                    markers.value = scene.scene_markers.map { it.asMarkerData(scene) }
                    studio.value = scene.studio?.studioData
                    this@SceneDetailsViewModel.scene = scene

                    loadingState.value = SceneLoadingState.Success(scene)
                    if (scene.performers.isNotEmpty()) {
                        performers.value =
                            queryEngine.findPerformers(performerIds = scene.performers.map { it.id })
                    }
                    if (scene.galleries.isNotEmpty()) {
                        galleries.value = queryEngine.getGalleries(scene.galleries.map { it.id })
                    }
                    if (!suggestions.isInitialized || suggestions.value?.isEmpty() == true) {
                        refreshSuggestions()
                    }
                } else {
                    loadingState.value = SceneLoadingState.Error
                }
            } catch (ex: Exception) {
                loadingState.value = SceneLoadingState.Error
                LoggingCoroutineExceptionHandler(
                    server,
                    viewModelScope,
                    toastMessage = "Error loading scene",
                ).handleException(ex)
            }
        }
        return this
    }

    private fun refreshSuggestions() {
        viewModelScope.launch(StashCoroutineExceptionHandler()) {
            scene?.let {
                suggestions.value = listOf()
                val filterArgs = createSceneSuggestionFilter(it)
                if (filterArgs != null) {
                    val supplier =
                        DataSupplierFactory(server.version)
                            .create<Query.Data, SlimSceneData, Query.Data>(filterArgs)
                    suggestions.value =
                        StashPagingSource<Query.Data, SlimSceneData, SlimSceneData, Query.Data>(
                            queryEngine,
                            supplier,
                        ).fetchPage(1, pageSize)
                }
            }
        }
    }

    fun addPerformer(performerId: String) = mutatePerformers(performerId, AddRemove.ADD)

    fun removePerformer(performerId: String) = mutatePerformers(performerId, AddRemove.REMOVE)

    private fun mutatePerformers(
        id: String,
        op: AddRemove,
    ) {
        val perfs = performers.value?.map { it.id }
        perfs?.let {
            val mutable = it.toMutableList()
            when (op) {
                AddRemove.ADD -> mutable.add(id)
                AddRemove.REMOVE -> mutable.remove(id)
            }
            viewModelScope.launch(exceptionHandler) {
                val results =
                    mutationEngine
                        .setPerformersOnScene(sceneId, mutable)
                        ?.performers
                        ?.map { it.performerData }
                        .orEmpty()
                performers.value = results
                if (op == AddRemove.ADD) {
                    results.firstOrNull { it.id == id }?.let { showAddPerf(it) }
                }
                refreshSuggestions()
            }
        }
    }

    fun addTag(id: String) = mutateTags(id, AddRemove.ADD)

    fun removeTag(id: String) = mutateTags(id, AddRemove.REMOVE)

    private fun mutateTags(
        id: String,
        op: AddRemove,
    ) {
        val ids = tags.value?.map { it.id }
        ids?.let {
            val mutable = it.toMutableList()
            when (op) {
                AddRemove.ADD -> mutable.add(id)
                AddRemove.REMOVE -> mutable.remove(id)
            }
            viewModelScope.launch(exceptionHandler) {
                val results =
                    mutationEngine
                        .setTagsOnScene(sceneId, mutable)
                        ?.tags
                        ?.map { it.tagData }
                        .orEmpty()
                tags.value = results
                if (op == AddRemove.ADD) {
                    results.firstOrNull { it.id == id }?.let { showAddTag(it) }
                }
                refreshSuggestions()
            }
        }
    }

    fun addGroup(id: String) = mutateGroup(id, AddRemove.ADD)

    fun removeGroup(id: String) = mutateGroup(id, AddRemove.REMOVE)

    private fun mutateGroup(
        id: String,
        op: AddRemove,
    ) {
        val ids = groups.value?.map { it.id }
        ids?.let {
            val mutable = it.toMutableList()
            when (op) {
                AddRemove.ADD -> mutable.add(id)
                AddRemove.REMOVE -> mutable.remove(id)
            }
            viewModelScope.launch(exceptionHandler) {
                val results =
                    mutationEngine
                        .setGroupsOnScene(sceneId, mutable)
                        ?.groups
                        ?.map { it.group.groupData }
                        .orEmpty()
                groups.value = results
                if (op == AddRemove.ADD) {
                    results.firstOrNull { it.id == id }?.let { showAddGroup(it) }
                }
                refreshSuggestions()
            }
        }
    }

    fun setStudio(id: String) = mutateStudio(id)

    fun removeStudio() = mutateStudio(null)

    private fun mutateStudio(id: String?) {
        viewModelScope.launch(exceptionHandler) {
            val result = mutationEngine.setStudioOnScene(sceneId, id)?.studio?.studioData
            studio.value = result
            if (result != null) {
                showSetStudio(result)
            }
            refreshSuggestions()
        }
    }

    fun addMarker(marker: MarkerData) {
        viewModelScope.launch(exceptionHandler) {
            val newMarker =
                mutationEngine.createMarker(
                    sceneId,
                    marker.seconds.toLongMilliseconds,
                    marker.primary_tag.slimTagData.id,
                )
            newMarker?.let {
                val m = newMarker.asMarkerData(scene!!)
                markers.value =
                    markers.value
                        ?.toMutableList()
                        ?.apply { add(m) }
                        ?.sortedBy { it.seconds }
                        ?: listOf(m)
                showAddMarker(m)
            }
        }
    }

    fun removeMarker(id: String) {
        viewModelScope.launch(exceptionHandler) {
            if (mutationEngine.deleteMarker(id)) {
                markers.value = markers.value?.filter { it.id != id }.orEmpty()
            }
        }
    }

    fun addGallery(id: String) = mutateGallery(id, AddRemove.ADD)

    fun removeGallery(id: String) = mutateGallery(id, AddRemove.REMOVE)

    private fun mutateGallery(
        id: String,
        op: AddRemove,
    ) {
        val ids = galleries.value?.map { it.id }
        ids?.let {
            val mutable = it.toMutableList()
            when (op) {
                AddRemove.ADD -> mutable.add(id)
                AddRemove.REMOVE -> mutable.remove(id)
            }
            viewModelScope.launch(exceptionHandler) {
                val results =
                    mutationEngine
                        .setGalleriesOnScene(sceneId, mutable)
                        ?.galleries
                        ?.map { it.galleryData }
                        .orEmpty()
                galleries.value = results
                if (op == AddRemove.ADD) {
                    results.firstOrNull { it.id == id }?.let { showAddGallery(it) }
                }
            }
        }
    }

    fun updateOCount(action: suspend MutationEngine.(String) -> OCounter) {
        viewModelScope.launch(exceptionHandler) {
            val newOCount = action.invoke(mutationEngine, sceneId)
            oCount.value = newOCount.count
        }
    }

    fun updateRating(rating100: Int) {
        viewModelScope.launch(exceptionHandler) {
            val newRating =
                mutationEngine.setRating(sceneId, rating100)?.rating100 ?: 0
            this@SceneDetailsViewModel.rating100.value = newRating
            showSetRatingToast(StashApplication.getApplication(), newRating)
        }
    }

    fun startRescrape(code: String? = null) {
        when (rescrapeState.value) {
            RescrapeState.Loading, is RescrapeState.Applying -> return
            else -> {}
        }
        val manualCode = code?.takeIf { it.isNotBlank() }
        rescrapeManualCode = manualCode
        rescrapeState.value = RescrapeState.Loading
        rescrapeJob =
            viewModelScope.launch {
                try {
                    val result = mutationEngine.rescrapeCandidates(sceneId, manualCode)
                    if (manualCode != null && result.manualCode == null) {
                        // Old plugin ignored the unknown arg; its candidates are for the file-name code
                        rescrapeState.value =
                            RescrapeState.Error(
                                StashApplication.getApplication().getString(R.string.rescrape_manual_unsupported),
                                null,
                                manualCode,
                            )
                    } else {
                        rescrapeState.value = RescrapeState.ShowCandidates(result)
                    }
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    Log.w(TAG, "Error querying rescrape candidates for $sceneId", ex)
                    rescrapeState.value = RescrapeState.Error(ex.message ?: ex.toString(), null, manualCode)
                }
            }
    }

    fun applyRescrape(url: String) {
        val current = rescrapeState.value
        val previous =
            when (current) {
                is RescrapeState.ShowCandidates -> current.result
                is RescrapeState.Error -> current.previous
                else -> return
            } ?: return
        rescrapeState.value = RescrapeState.Applying(previous)
        rescrapeJob =
            viewModelScope.launch {
                try {
                    val result = mutationEngine.rescrapeApply(sceneId, url, rescrapeManualCode)
                    if (result.ok) {
                        rescrapeManualCode = null
                        rescrapeState.value = RescrapeState.Idle
                        showShort(
                            StashApplication.getApplication().getString(R.string.rescrape_done),
                        )
                        init()
                    } else {
                        rescrapeState.value =
                            RescrapeState.Error(
                                result.error
                                    ?: StashApplication.getApplication().getString(R.string.rescrape_failed),
                                previous,
                            )
                    }
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    Log.w(TAG, "Error applying rescrape for $sceneId", ex)
                    rescrapeState.value = RescrapeState.Error(ex.message ?: ex.toString(), previous)
                }
            }
    }

    fun cancelRescrape() {
        rescrapeJob?.cancel()
        rescrapeJob = null
        rescrapeManualCode = null
        rescrapeState.value = RescrapeState.Idle
    }

    fun startMerge() {
        when (mergeState.value) {
            MergeState.Loading, is MergeState.Running -> return
            else -> {}
        }
        cancelMergeJobs()
        mergeState.value = MergeState.Loading
        mergeJob =
            viewModelScope.launch {
                try {
                    val result = mutationEngine.mergeCandidates(sceneId)
                    val ids = result.candidates.map { it.sceneId }.toSet()
                    val selected = result.suggestedSceneIds.filter { it in ids }
                    mergeState.value = MergeState.Selecting(result, selected, result.plan)
                    loadMergePreviews(result.candidates.map { it.sceneId })
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    Log.w(TAG, "Error querying merge candidates for $sceneId", ex)
                    mergeState.value = MergeState.Failed(ex.message ?: ex.toString())
                }
            }
    }

    fun toggleMergeSelection(candidateSceneId: String) {
        val current = mergeState.value as? MergeState.Selecting ?: return
        if (current.submitting) return
        val newSet =
            if (candidateSceneId in current.selected) {
                current.selected - candidateSceneId
            } else {
                current.selected + candidateSceneId
            }
        // Keep the candidate list order; the plugin orders by part number when it can
        val selected = current.result.candidates.map { it.sceneId }.filter { it in newSet }
        mergeCheckJob?.cancel()
        if (selected.size < 2) {
            mergeState.value = current.copy(selected = selected, plan = null, checking = false, error = null)
            return
        }
        mergeState.value = current.copy(selected = selected, plan = null, checking = true, error = null)
        mergeCheckJob =
            viewModelScope.launch {
                // Debounce quick D-pad toggles
                delay(400)
                val newState =
                    try {
                        val plan = mutationEngine.mergeCheck(selected)
                        (mergeState.value as? MergeState.Selecting)?.copy(plan = plan, checking = false)
                    } catch (ex: CancellationException) {
                        throw ex
                    } catch (ex: Exception) {
                        Log.w(TAG, "Error checking merge of $selected", ex)
                        (mergeState.value as? MergeState.Selecting)
                            ?.copy(checking = false, error = ex.message ?: ex.toString())
                    }
                if (newState != null && newState.selected == selected) {
                    mergeState.value = newState
                }
            }
    }

    /**
     * Starts the merge. Without [force], asks first (via [MergeState.Selecting.forcePrompt]) when a
     * selected part already carries the "可刪" tag, or when the plugin says this set was merged before.
     */
    fun confirmMerge(force: Boolean = false) {
        val current =
            (mergeState.value as? MergeState.Selecting)?.copy(forcePrompt = false) ?: return
        if (current.submitting || current.checking || current.plan?.ok != true) return
        val selected = current.selected
        if (!force &&
            current.result.candidates.any { it.sceneId in selected && it.alreadyMerged }
        ) {
            mergeState.value = current.copy(forcePrompt = true, error = null)
            return
        }
        mergeCheckJob?.cancel()
        mergeState.value = current.copy(submitting = true, error = null)
        mergeJob =
            viewModelScope.launch {
                try {
                    val result = mutationEngine.mergeStart(selected, force)
                    if (result.status == MergeStatusResult.STATUS_REJECTED &&
                        !force &&
                        result.newSceneId != null
                    ) {
                        // This exact set was merged before: let the user decide whether to redo it
                        mergeState.value =
                            current.copy(
                                plan = result.plan ?: current.plan,
                                submitting = false,
                                existingSceneId = result.newSceneId,
                                forcePrompt = true,
                            )
                        return@launch
                    }
                    if (result.status == MergeStatusResult.STATUS_REJECTED) {
                        val app = StashApplication.getApplication()
                        val lines =
                            result.problems.ifEmpty {
                                listOf(result.message ?: app.getString(R.string.merge_rejected))
                            }
                        mergeState.value =
                            current.copy(
                                plan = result.plan ?: current.plan,
                                submitting = false,
                                error = lines.joinToString("\n"),
                                existingSceneId = result.newSceneId,
                            )
                        return@launch
                    }
                    val key = result.key
                    if (key == null) {
                        mergeState.value =
                            current.copy(submitting = false, error = result.message ?: result.status)
                        return@launch
                    }
                    pollMergeStatus(key, current.plan?.outputName, result)
                } catch (ex: CancellationException) {
                    throw ex
                } catch (ex: Exception) {
                    Log.w(TAG, "Error starting merge of $selected", ex)
                    mergeState.value = current.copy(submitting = false, error = ex.message ?: ex.toString())
                }
            }
    }

    /** Closes the "already merged, force?" question and goes back to picking parts */
    fun dismissMergeForcePrompt() {
        val current = mergeState.value as? MergeState.Selecting ?: return
        mergeState.value = current.copy(forcePrompt = false)
    }

    private suspend fun pollMergeStatus(
        key: String,
        outputName: String?,
        first: MergeStatusResult,
    ) {
        var status = first
        var failures = 0
        while (true) {
            when (status.status) {
                MergeStatusResult.STATUS_SUCCESS -> {
                    mergeState.value = MergeState.Success(status.newSceneId, outputName, status.subtitles)
                    return
                }

                MergeStatusResult.STATUS_FAILED -> {
                    mergeState.value =
                        MergeState.Failed(
                            status.error
                                ?: StashApplication.getApplication().getString(R.string.merge_failed),
                        )
                    return
                }

                else ->
                    mergeState.value =
                        MergeState.Running(key, outputName, status.status, status.step ?: status.message)
            }
            delay(MERGE_POLL_INTERVAL_MS)
            try {
                status = mutationEngine.mergeStatus(key)
                failures = 0
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                // Keep polling through brief network hiccups; the merge runs on the server anyway
                Log.w(TAG, "Error polling merge status $key", ex)
                if (++failures >= 5) {
                    mergeState.value = MergeState.Failed(ex.message ?: ex.toString())
                    return
                }
            }
        }
    }

    /**
     * Loads each candidate's sprite frames from roughly its first minute, so the parts can be
     * told apart and put in order by eye. Falls back to the cover screenshot without sprites.
     */
    private fun loadMergePreviews(sceneIds: List<String>) {
        mergePreviewJob?.cancel()
        mergePreviews.value = emptyMap()
        mergePreviewJob =
            viewModelScope.launch {
                val previews =
                    sceneIds
                        .map { id ->
                            async {
                                try {
                                    val scene = queryEngine.getScene(id) ?: return@async null
                                    val frames =
                                        scene.paths.vtt
                                            ?.takeIf { it.isNotBlank() }
                                            ?.let { fetchSpriteData(server, id, it) }
                                            .orEmpty()
                                    // Frames are in time order: the ones in the first minute, at least
                                    // MIN (sprites are often ~36 s apart), at most MAX
                                    val opening = frames.count { it.start < MERGE_PREVIEW_SPAN }
                                    val count = opening.coerceIn(MERGE_PREVIEW_MIN_FRAMES, MERGE_PREVIEW_MAX_FRAMES)
                                    id to MergePreview(frames.take(count), scene.paths.screenshot)
                                } catch (ex: CancellationException) {
                                    throw ex
                                } catch (ex: Exception) {
                                    Log.w(TAG, "Error loading merge preview for $id", ex)
                                    null
                                }
                            }
                        }.awaitAll()
                        .filterNotNull()
                        .toMap()
                mergePreviews.value = previews
            }
    }

    private fun cancelMergeJobs() {
        mergePreviewJob?.cancel()
        mergePreviewJob = null
        mergeJob?.cancel()
        mergeJob = null
        mergeCheckJob?.cancel()
        mergeCheckJob = null
    }

    /** Closes the dialog. A merge already queued keeps running on the server. */
    fun cancelMerge() {
        val wasRunning =
            when (val s = mergeState.value) {
                is MergeState.Running -> true
                is MergeState.Selecting -> s.submitting
                else -> false
            }
        cancelMergeJobs()
        mergeState.value = MergeState.Idle
        if (wasRunning) {
            showShort(StashApplication.getApplication().getString(R.string.merge_continues_in_background))
        }
    }

    fun deleteScene(
        deleteFiles: Boolean,
        deleteGenerated: Boolean,
        onDeleted: (success: Boolean, errorMessage: String?) -> Unit,
    ) {
        loadingState.value = SceneLoadingState.Loading
        viewModelScope.launch(exceptionHandler) {
            val result = runCatching { mutationEngine.deleteScene(sceneId, deleteFiles, deleteGenerated) }
            val error = result.exceptionOrNull()
            if (error is CancellationException) throw error
            if (error != null) Log.e(TAG, "Failed to delete scene $sceneId", error)
            val success = result.getOrDefault(false)
            if (!success) {
                scene?.let { loadingState.value = SceneLoadingState.Success(it) }
            }
            val message =
                when {
                    success -> null
                    error != null -> describeDeleteError(error)
                    else -> "伺服器沒有刪除這部影片。"
                }
            onDeleted(success, message)
        }
    }

    companion object {
        private const val TAG = "SceneDetailsViewModel"
        private const val MERGE_POLL_INTERVAL_MS = 4_000L
        private val MERGE_PREVIEW_SPAN = 60.seconds
        private const val MERGE_PREVIEW_MIN_FRAMES = 3
        private const val MERGE_PREVIEW_MAX_FRAMES = 4
        val SERVER_KEY = object : CreationExtras.Key<StashServer> {}
        val SCENE_ID_KEY = object : CreationExtras.Key<String> {}
        val PAGE_SIZE_KEY = object : CreationExtras.Key<Int> {}
        val Factory: ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    val server = this[SERVER_KEY]!!
                    val sceneId = this[SCENE_ID_KEY]!!
                    val pageSize = this[PAGE_SIZE_KEY]!!
                    SceneDetailsViewModel(server, sceneId, pageSize)
                }
            }
    }
}

sealed class RescrapeState {
    data object Idle : RescrapeState()

    data object Loading : RescrapeState()

    data class ShowCandidates(
        val result: RescrapeCandidatesResult,
    ) : RescrapeState()

    data class Applying(
        val result: RescrapeCandidatesResult,
    ) : RescrapeState()

    /** [previous] is kept so the candidate list can stay visible after a failed apply */
    data class Error(
        val message: String,
        val previous: RescrapeCandidatesResult?,
        /** Hand-typed 番號 in use when there is no [previous] result to read it from */
        val code: String? = null,
    ) : RescrapeState()

    /** The hand-typed 番號 this state belongs to, if any */
    val manualCode: String?
        get() =
            when (this) {
                is ShowCandidates -> result.manualCode
                is Applying -> result.manualCode
                is Error -> previous?.manualCode ?: code
                else -> null
            }
}

sealed class SceneLoadingState {
    data object Loading : SceneLoadingState()

    data object Error : SceneLoadingState()

    data class Success(
        val scene: FullSceneData,
    ) : SceneLoadingState()
}

enum class AddRemove {
    ADD,
    REMOVE,
    ;

    fun exec(
        id: String,
        list: MutableList<String>,
    ) {
        if (this == ADD) {
            list.add(id)
        } else {
            list.remove(id)
        }
    }
}

/** State of the "合併分集…" flow (merge_scenes plugin) */
sealed class MergeState {
    data object Idle : MergeState()

    /** Querying candidates */
    data object Loading : MergeState()

    data class Selecting(
        val result: MergeCandidatesResult,
        /** Checked scene ids, in candidate list order */
        val selected: List<String>,
        /** Plan for [selected]; null while checking or when fewer than two are checked */
        val plan: MergePlan?,
        val checking: Boolean = false,
        /** The merge call is in flight */
        val submitting: Boolean = false,
        /** Check error, or the problems of a REJECTED merge */
        val error: String? = null,
        /** Set when the plugin says this set was already merged into that scene */
        val existingSceneId: String? = null,
        /** Ask whether to force a merge of parts that were already merged */
        val forcePrompt: Boolean = false,
    ) : MergeState()

    data class Running(
        val key: String,
        val outputName: String?,
        val status: String,
        val step: String?,
    ) : MergeState()

    data class Success(
        val newSceneId: String?,
        val outputName: String?,
        val subtitles: List<String>,
    ) : MergeState()

    data class Failed(
        val message: String,
    ) : MergeState()
}

/** Opening frames of a merge candidate; [frames] is empty when the scene has no sprites */
data class MergePreview(
    val frames: List<SpriteData>,
    val screenshotUrl: String?,
)
