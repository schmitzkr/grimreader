package com.schmitzkr.grimreader.data

import com.schmitzkr.grimreader.core.api.readingStats
import com.schmitzkr.grimreader.core.stats.ReadingStats
import javax.inject.Inject
import javax.inject.Singleton

/** What the stats screen reads. */
@Singleton
class StatsRepository @Inject constructor(private val clients: ClientHolder) {
    suspend fun load(): ReadingStats = clients.current().readingStats()
}
