package com.github.damontecres.stashapp.suppliers

import android.util.Log
import com.apollographql.apollo.api.Optional
import com.apollographql.apollo.api.Query
import com.apollographql.apollo.exception.ApolloException
import com.github.damontecres.stashapp.api.fragment.StashData
import com.github.damontecres.stashapp.api.type.FindFilterType
import com.github.damontecres.stashapp.data.DataType
import com.github.damontecres.stashapp.suppliers.StashPagingSource.DataTransform
import com.github.damontecres.stashapp.util.QueryEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * A PagingSource for Stash
 */
class StashPagingSource<T : Query.Data, D : StashData, S : Any, C : Query.Data>(
    private val queryEngine: QueryEngine,
    private val dataSupplier: DataSupplier<T, D, C>,
    private val transform: DataTransform<D, S>,
) {
    constructor(
        queryEngine: QueryEngine,
        dataSupplier: DataSupplier<T, D, C>,
    ) : this(
        queryEngine,
        dataSupplier,
        DataTransform { _, _, item -> item as S },
    )

    private var count: Int? = null

    interface DataSupplier<T : Query.Data, D : StashData, C : Query.Data> {
        val dataType: DataType

        /**
         * Create query with the given filter
         *
         * @param filter the filter to use
         */
        fun createQuery(filter: FindFilterType?): Query<T>

        /**
         * Parse the data returned from the query created by [createQuery]
         *
         * @param data the Query's data object
         * @return The list of data along with the total count
         */
        fun parseQuery(data: T): List<D>

        /**
         * Get the default find filter
         */
        fun getDefaultFilter(): FindFilterType

        fun createCountQuery(filter: FindFilterType?): Query<C>

        fun parseCountQuery(data: C): Int
    }

    suspend fun fetchPage(
        page: Int,
        loadSize: Int,
    ): List<S> =
        withContext(Dispatchers.IO) {
            val filter =
                dataSupplier.getDefaultFilter().copy(
                    per_page = Optional.present(loadSize),
                    page = Optional.present(page),
                )
            if (DEBUG) Log.v(TAG, "page=$page, loadSize=$loadSize, findFilter=$filter")
            val query = dataSupplier.createQuery(filter)
            val queryResult = withRetry("fetchPage", page) { queryEngine.executeQuery(query) }
            if (queryResult.data != null) {
                val data =
                    dataSupplier
                        .parseQuery(queryResult.data!!)
                        .mapIndexed { index, item ->
                            transform.transform(page, index, item)
                        }
                return@withContext data
            } else {
                return@withContext listOf()
            }
        }

    suspend fun getCount(): Int =
        withContext(Dispatchers.IO) {
            if (count != null) {
                return@withContext count!!
            }
            val query = dataSupplier.createCountQuery(dataSupplier.getDefaultFilter())
            val queryResult = withRetry("getCount", 0) { queryEngine.executeQuery(query) }.data!!
            count = dataSupplier.parseCountQuery(queryResult)
            return@withContext count!!
        }

    /**
     * Runs [block], retrying transient failures (Apollo network/HTTP/parse errors) with backoff.
     * GraphQL error responses and cancellation are never retried.
     */
    private suspend fun <R> withRetry(
        name: String,
        page: Int,
        block: suspend () -> R,
    ): R {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                val transient = ex.cause is ApolloException
                if (!transient || attempt >= RETRY_DELAYS_MS.size) {
                    throw ex
                }
                Log.w(
                    TAG,
                    "$name page=$page failed (attempt ${attempt + 1}/${RETRY_DELAYS_MS.size + 1}), retrying: ${ex.message}",
                )
                delay(RETRY_DELAYS_MS[attempt])
                attempt++
            }
        }
    }

    companion object {
        private const val TAG = "StashPagingSource"
        private val RETRY_DELAYS_MS = longArrayOf(1000L, 2000L, 4000L)
        private const val DEBUG = false
    }

    fun interface DataTransform<D, S> {
        fun transform(
            page: Int,
            index: Int,
            item: D,
        ): S
    }
}
