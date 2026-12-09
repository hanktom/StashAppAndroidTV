package com.github.damontecres.stashapp.util

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.github.damontecres.stashapp.StashApplication
import com.github.damontecres.stashapp.api.fragment.StashData
import com.github.damontecres.stashapp.suppliers.FilterArgs
import com.github.damontecres.stashapp.suppliers.StashPagingSource
import com.google.common.cache.CacheBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class ComposePager<T : StashData>(
    val filter: FilterArgs,
    private val source: StashPagingSource<*, *, T, *>,
    private val scope: CoroutineScope,
    private val pageSize: Int = 25,
    cacheSize: Long = 32,
) : AbstractList<T?>() {
    private var items by mutableStateOf(ItemList<T>(0, pageSize, mapOf()))
    private var totalCount by mutableIntStateOf(-1)
    private val mutex = Mutex()

    /** Ids that already triggered a re-fetch in [dedupe] */
    private val resyncedIds = HashSet<String>()

    /** Failed loads per page since its last success, guarded by [mutex] */
    private val failureCounts = HashMap<Int, Int>()

    /** The fetch currently running for each page, guarded by itself */
    private val inFlight = HashMap<Int, Job>()
    private val cachedPages =
        CacheBuilder
            .newBuilder()
            .maximumSize(cacheSize)
            .build<Int, List<T>>()

    suspend fun init() {
        totalCount = source.getCount()
    }

    override operator fun get(index: Int): T? {
        if (index in 0..<totalCount) {
            val item = items[index]
            if (item == null) {
                fetchPage(index)
            }
            return item
        } else {
            throw IndexOutOfBoundsException("$index of $totalCount")
        }
    }

    suspend fun getBlocking(position: Int): T? {
        if (position in 0..<totalCount) {
            val item = items[position]
            if (item == null) {
                fetchPage(position).join()
                return items[position]
            }
            return item
        } else {
            throw IndexOutOfBoundsException("$position of $totalCount")
        }
    }

    override val size: Int
        get() = totalCount

    /**
     * Fetch the page containing [position]. Every visible cell of a missing page calls [get], so a
     * page has at most one fetch in flight at a time and the others reuse its [Job].
     */
    private fun fetchPage(position: Int): Job {
        val pageNumber = position / pageSize + 1
        synchronized(inFlight) {
            inFlight[pageNumber]?.let { if (it.isActive) return it }
            val job =
                scope.launchIO {
                    try {
                        loadPage(pageNumber)
                    } finally {
                        synchronized(inFlight) {
                            if (inFlight[pageNumber] === coroutineContext[Job]) {
                                inFlight.remove(pageNumber)
                            }
                        }
                    }
                }
            inFlight[pageNumber] = job
            return job
        }
    }

    /**
     * Load a page, retrying a failed request a few times. If it still fails, the page is left out
     * of the cache and, after a delay, [items] is replaced so that the grid recomposes and [get]
     * tries again (a limited number of times). Otherwise a failed page would stay blank forever,
     * because nothing would cause the grid to ask for it again.
     */
    private suspend fun loadPage(pageNumber: Int) {
        val failed =
            mutex.withLock {
                if (cachedPages.getIfPresent(pageNumber) != null) return
                if (DEBUG) Log.v(TAG, "fetchPage: $pageNumber")
                val result = fetchWithRetry(pageNumber)
                if (result != null) {
                    failureCounts.remove(pageNumber)
                    cachedPages.put(pageNumber, dedupe(pageNumber, result))
                    items = ItemList(totalCount, pageSize, cachedPages.asMap())
                    false
                } else {
                    true
                }
            }
        if (!failed) return
        // The mutex is not held while waiting, so other pages can still load
        val failures = mutex.withLock { failureCounts.merge(pageNumber, 1, Int::plus)!! }
        if (failures <= MAX_AUTO_RETRIGGERS) {
            delay(RETRIGGER_DELAY_MS)
            mutex.withLock {
                if (cachedPages.getIfPresent(pageNumber) == null) {
                    items = ItemList(totalCount, pageSize, cachedPages.asMap())
                }
            }
        } else {
            Log.e(TAG, "Page $pageNumber failed $failures times, not retrying automatically")
        }
    }

    /** Returns the page, or null if every attempt failed. Called with [mutex] held. */
    private suspend fun fetchWithRetry(pageNumber: Int): List<T>? {
        var lastException: Exception? = null
        for (attempt in 1..FETCH_ATTEMPTS) {
            try {
                return source.fetchPage(pageNumber, pageSize)
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                lastException = ex
                Log.w(TAG, "Fetching page $pageNumber failed (attempt $attempt of $FETCH_ATTEMPTS)", ex)
                if (attempt < FETCH_ATTEMPTS) {
                    delay(RETRY_BASE_DELAY_MS * attempt)
                }
            }
        }
        Log.e(TAG, "Fetching page $pageNumber failed after $FETCH_ATTEMPTS attempts", lastException)
        if (!failureCounts.containsKey(pageNumber)) {
            // Only tell the user the first time a page fails, not on every automatic retry
            val message = "載入第 $pageNumber 頁失敗：${lastException?.message}"
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(StashApplication.getApplication(), message, Toast.LENGTH_LONG).show()
            }
        }
        return null
    }

    /**
     * Pages are fetched separately with offset pagination, so if the server's results shift between
     * fetches (e.g. a scene was edited and its sort value changed, or sort ties are ordered
     * differently), the same item can appear in two pages and be shown twice in the grid.
     *
     * The first time an item is seen twice, the other cached pages are dropped so they are re-fetched
     * consistently with the server's current order. If it still shows up twice afterwards (the
     * order is unstable), the page is kept as is and the item is shown twice: dropping it would make
     * the page shorter than [pageSize], and since [ItemList] finds items by `position % pageSize`,
     * the positions at the end of the page would then stay blank.
     */
    private fun dedupe(
        pageNumber: Int,
        data: List<T>,
    ): List<T> {
        val otherIds =
            cachedPages
                .asMap()
                .filterKeys { it != pageNumber }
                .values
                .flatMapTo(HashSet()) { page -> page.map { it.id } }
        val duplicates = data.filter { it.id in otherIds }.mapTo(HashSet()) { it.id }
        if (duplicates.isEmpty()) {
            return data
        }
        return if (resyncedIds.addAll(duplicates)) {
            Log.w(TAG, "Page $pageNumber overlaps other pages (${duplicates.size} items), re-fetching them")
            cachedPages.invalidateAll()
            data
        } else {
            Log.w(TAG, "Page $pageNumber still overlaps other pages (${duplicates.size} items), keeping them")
            data
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false

        other as ComposePager<*>

        if (filter != other.filter) return false
        if (pageSize != other.pageSize) return false

        return true
    }

    override fun hashCode(): Int {
        var result = filter.hashCode()
        result = 31 * result + pageSize
        return result
    }

    companion object {
        private const val TAG = "ComposePager"
        private const val DEBUG = false
        private const val FETCH_ATTEMPTS = 3
        private const val RETRY_BASE_DELAY_MS = 1000L
        private const val RETRIGGER_DELAY_MS = 5000L
        private const val MAX_AUTO_RETRIGGERS = 3
    }

    class ItemList<T : StashData>(
        val size: Int,
        val pageSize: Int,
        val pages: Map<Int, List<T>>,
    ) {
        operator fun get(position: Int): T? {
            val page = position / pageSize + 1
            val data = pages[page]
            if (data != null) {
                val index = position % pageSize
                if (index in data.indices) {
                    return data[index]
                } else {
                    // This can happen when items are removed while scrolling through a filter
                    Log.w(
                        TAG,
                        "Index $index not in data: position=$position, data.size=${data.size}",
                    )
                    return null
                }
            } else {
                return null
            }
        }
    }
}
