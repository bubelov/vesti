package org.vestifeed.ai

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.vestifeed.http.vestiFetchHttpClient
import org.vestifeed.json.objectOrNull
import org.vestifeed.json.parseJsonObject
import org.vestifeed.json.stringOrNull

/**
 * Reads a page through DeepSeek's Fetch API, which returns the article as
 * Markdown together with the page's title: the extraction DeepSeek's chat does
 * when it follows a link, exposed as a plain JSON call.
 *
 * The key is the reader's own, entered in settings.
 */
class DeepSeekFetch(
    userAgent: String,
    private val client: HttpClient = vestiFetchHttpClient(
        userAgent = userAgent,
        // The page is read server-side; a heavy page takes a few seconds, and
        // DeepSeek gives up on its own well within a minute. The socket budget
        // must match the request budget or a silent fetch fails at 10s.
        requestTimeoutMillis = 60_000,
        socketTimeoutMillis = 60_000,
    ),
) {
    /**
     * The page at [url], or a failure whose message is meant for the reader: the
     * API explains its own refusals (an unreadable page, an exhausted balance, a
     * key that is no longer valid).
     */
    suspend fun fetch(url: String, apiKey: String): Result<DeepSeekPage> = try {
        Result.success(fetchOrThrow(url, apiKey))
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private suspend fun fetchOrThrow(url: String, apiKey: String): DeepSeekPage {
        val response = client.post(FETCH_ENDPOINT) {
            header(HttpHeaders.Authorization, "Bearer $apiKey")
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject { put("url", url) }.toString())
        }
        val body = response.bodyAsText()
        // Errors follow the OpenAI-compatible envelope, as do the endpoints.
        val json = runCatching { parseJsonObject(body) }.getOrNull()

        if (!response.status.isSuccess()) {
            throw DeepSeekException(
                json?.objectOrNull("error")?.stringOrNull("message")
                    ?: "fetch failed with HTTP ${response.status.value}",
            )
        }

        val page = DeepSeekPage(
            title = json?.stringOrNull("title").orEmpty(),
            markdown = json?.stringOrNull("content").orEmpty(),
        )
        // A 200 with nothing extractable is what the API reports for a page it
        // read but could not turn into Markdown; there is nothing to show.
        if (page.markdown.isBlank()) throw DeepSeekException("no readable content")
        return page
    }
}

/** The title and Markdown body of a fetched page. */
data class DeepSeekPage(val title: String, val markdown: String)

/** A fetch failure whose message can be shown to the reader as-is. */
class DeepSeekException(message: String) : Exception(message)

private const val FETCH_ENDPOINT = "https://api.deepseek.com/v1/tools/fetch"
