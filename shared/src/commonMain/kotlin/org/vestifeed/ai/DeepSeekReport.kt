package org.vestifeed.ai

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.vestifeed.http.vestiFetchHttpClient
import org.vestifeed.json.objectOrNull
import org.vestifeed.json.parseJsonObject
import org.vestifeed.json.stringOrNull

/**
 * Writes a neutral executive summary of an entry by asking the chat model to
 * research it: the request declares DeepSeek's server-side web tools, so the
 * model searches, opens the pages it finds and reads the entry's own link before
 * answering. The client executes no tool; it only reads the answer.
 *
 * The answer is streamed for two reasons: a run for one news entry took about
 * ninety seconds while it read eight pages, and the caller can show the text as
 * it is written instead of a minute and a half of nothing. Streaming also keeps
 * the connection from going quiet long enough for the shared client's socket
 * budget to drop it.
 *
 * The tools are free; the tokens are not, and they are paid for by the reader's
 * own key, entered in settings.
 */
class DeepSeekReport(
    userAgent: String,
    private val client: HttpClient = vestiFetchHttpClient(userAgent = userAgent),
) {
    /**
     * The report for the entry called [title] at [url], or a failure whose
     * message is meant for the reader. [onPartial] receives the Markdown
     * written so far, and is called from the request's own thread.
     */
    suspend fun prepare(
        title: String,
        url: String?,
        apiKey: String,
        onPartial: (String) -> Unit = {},
    ): Result<DeepSeekReportBody> = try {
        Result.success(prepareOrThrow(title, url, apiKey, onPartial))
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private suspend fun prepareOrThrow(
        title: String,
        url: String?,
        apiKey: String,
        onPartial: (String) -> Unit,
    ): DeepSeekReportBody {
        val response = client.post(CHAT_ENDPOINT) {
            header(HttpHeaders.Authorization, "Bearer $apiKey")
            contentType(ContentType.Application.Json)
            // The model can sit silent between search steps; the shared client's
            // socket budget is meant for feed fetches, not for this.
            timeout {
                socketTimeoutMillis = QUIET_TIMEOUT_MILLIS
                requestTimeoutMillis = TOTAL_TIMEOUT_MILLIS
            }
            setBody(chatRequest(title, url))
        }

        if (!response.status.isSuccess()) {
            // Errors are a plain JSON body even for a streaming request.
            val json = runCatching { parseJsonObject(response.bodyAsText()) }.getOrNull()
            val error = json?.objectOrNull("error")
            throw DeepSeekException(
                error?.let { errorMessage(it) }
                    ?: "report failed with HTTP ${response.status.value}",
            )
        }

        val markdown = StringBuilder()
        var sources = emptyList<ReportSource>()
        var finished = false
        val channel = response.bodyAsChannel()
        while (true) {
            val line = channel.readUTF8Line() ?: break
            // Blank lines separate events and `: keep-alive` comments are not
            // events at all.
            if (!line.startsWith(DATA_PREFIX)) continue
            val payload = line.removePrefix(DATA_PREFIX).trim()
            if (payload == DONE_SENTINEL) {
                finished = true
                break
            }

            val chunk = runCatching { parseJsonObject(payload) }.getOrNull() ?: continue
            // A request that fails after the answer started reports the error in
            // the stream rather than in the status.
            chunk.objectOrNull("error")?.let { throw DeepSeekException(errorMessage(it)) }

            val delta = (chunk["choices"] as? kotlinx.serialization.json.JsonArray)
                ?.firstOrNull()
                ?.let { it as? JsonObject }
                ?.objectOrNull("delta") ?: continue
            delta.stringOrNull("content")?.takeIf { it.isNotEmpty() }?.let { piece ->
                markdown.append(piece)
                onPartial(markdown.toString())
            }
            // Citations can arrive with the answer chunks or together in the
            // last chunk; accumulate and deduplicate either way.
            val chunkSources = sources(delta)
            if (chunkSources.isNotEmpty()) {
                sources = (sources + chunkSources).distinctBy { it.url }
            }
        }

        // Without the sentinel the answer was cut off mid-sentence — a dropped
        // connection or a server-side failure; half a report is not a report.
        if (!finished) throw DeepSeekException("the answer stopped early")

        val text = markdown.toString().trim()
        // A refused answer streams no text at all and ends with content_filter.
        if (text.isEmpty()) throw DeepSeekException("the model refused to answer")
        return DeepSeekReportBody(markdown = text, sources = sources)
    }

    private fun chatRequest(title: String, url: String?): String = buildJsonObject {
        put("model", MODEL)
        // Thinking turns the search tool into deep thinking search: the model
        // searches, opens pages and checks facts between steps.
        put("thinking", buildJsonObject { put("type", "enabled") })
        put(
            "tools",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("type", "deepseek_web_search")
                        put("name", "deepseek_web_search")
                    },
                )
                add(
                    buildJsonObject {
                        put("type", "deepseek_read_url")
                        put("name", "deepseek_read_url")
                    },
                )
            },
        )
        put(
            "messages",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("role", "system")
                        put("content", SYSTEM_PROMPT)
                    },
                )
                add(
                    buildJsonObject {
                        put("role", "user")
                        put("content", buildString {
                            append("Title: ").append(title)
                            if (!url.isNullOrBlank()) append("\nURL: ").append(url)
                        })
                    },
                )
            },
        )
        put("stream", true)
    }.toString()

    /**
     * The pages cited by an answer or one of its chunks, in the order it cites
     * them. The API returns citations beside the text rather than inside it, so
     * the reader adds its own source list.
     */
    private fun sources(container: JsonObject?): List<ReportSource> {
        val annotations = (container?.get("annotations") as? kotlinx.serialization.json.JsonArray)
            ?: return emptyList()
        return annotations
            .mapNotNull { (it as? JsonObject)?.objectOrNull("url_citation") }
            .mapNotNull { citation ->
                val raw = citation.stringOrNull("url")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@mapNotNull null
                // The API numbers the citations of one page as `#1`, `#2`; the
                // fragment means nothing on the page itself.
                ReportSource(url = CITATION_SUFFIX.replace(raw, ""), title = citation.stringOrNull("title"))
            }
            .distinctBy { it.url }
    }
}

/** What the model wrote, plus the pages it cited. */
data class DeepSeekReportBody(val markdown: String, val sources: List<ReportSource>)

/** A cited page. [title] is null when the API could not name it. */
data class ReportSource(val url: String, val title: String?)

private const val CHAT_ENDPOINT = "https://api.deepseek.com/chat/completions"

private const val MODEL = "deepseek-flash"

private const val DATA_PREFIX = "data:"

private const val DONE_SENTINEL = "[DONE]"

/** How long a single silent stretch of the answer may last. */
private const val QUIET_TIMEOUT_MILLIS = 120_000L

/** How long the whole researched answer may take. */
private const val TOTAL_TIMEOUT_MILLIS = 300_000L

/** The citation counter the API appends to a URL, e.g. `#1`. */
private val CITATION_SUFFIX = Regex("""#\d+$""")

private val SYSTEM_PROMPT = """
    You write executive summaries for a feed reader. Given an entry's title and
    link, search the web for a few independent sources, read the ones that matter,
    and write a neutral executive summary: what happened or what the piece argues,
    the key facts and figures, and where sources disagree.

    Be balanced and attribute claims to their source. Do not speculate and do not
    take a side. Answer in the same language as the title. Use Markdown: two or
    three short paragraphs, then a "Key points" list of three to five bullets. The
    reader prints the sources you cite separately, so do not add your own list.
""".trimIndent()

/** The API's own explanation of a failure, as a message the reader can show. */
private fun errorMessage(error: JsonObject): String =
    error.stringOrNull("message")?.takeIf { it.isNotBlank() } ?: "the model refused the request"
