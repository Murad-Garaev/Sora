package io.github.sadami3066.sora.web

import io.github.sadami3066.sora.sdk.ai.RunSignal

const val WEB_SEARCH_MAX_RESULTS = 10
const val WEB_FETCH_MAX_CHARS = 30_000

interface WebProvider {
    suspend fun search(query: String, maxResults: Int): WebSearchResult

    suspend fun fetch(url: String, maxChars: Int): String

    suspend fun search(query: String, maxResults: Int, signal: RunSignal?): WebSearchResult {
        signal?.throwIfAborted()
        return search(query, maxResults)
    }

    suspend fun fetch(url: String, maxChars: Int, signal: RunSignal?): String {
        signal?.throwIfAborted()
        return fetch(url, maxChars)
    }
}

data class WebSearchResult(
    val items: List<WebSearchItem>,
)

data class WebSearchItem(
    val title: String,
    val url: String,
    val snippet: String,
    val date: String? = null,
)
