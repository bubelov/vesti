@file:OptIn(ExperimentalMaterial3Api::class)

package org.vestifeed.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.vestifeed.db.table.EntryTable
import org.vestifeed.parser.AtomLinkRel
import org.vestifeed.platform.proxiedUrl
import org.vestifeed.ui.AppState
import org.vestifeed.ui.RetryingAsyncImage
import org.vestifeed.ui.TestTags
import org.vestifeed.ui.i18n.formatLocalizedDate
import org.vestifeed.ui.icons.MaterialSymbol
import org.vestifeed.ui.icons.MaterialSymbols
import org.vestifeed.ui.metaLine
import org.vestifeed.ui.resources.Res
import org.vestifeed.ui.resources.cannot_find_entry_with_id_s
import org.vestifeed.ui.resources.close_search
import org.vestifeed.ui.resources.find_in_page
import org.vestifeed.ui.resources.find_match_n_of_n
import org.vestifeed.ui.resources.next_match
import org.vestifeed.ui.resources.no_content
import org.vestifeed.ui.resources.previous_match

/**
 * The entry reader. It renders the body as a sequence of prose paragraphs and
 * inline pictures; the entry's actions (bookmark, open, share, mark read) live
 * in the app bar, which reads the state published here by [reload]. The app-bar
 * Search action opens an in-entry find bar that highlights matches in the prose.
 *
 * The prose is capped at [ReadingWidth] and centred, so a desktop window does
 * not stretch it into uncomfortably long lines. Text is selectable, which the
 * reading use case wants on hosts with a pointer.
 */
@Composable
internal fun EntryScreen(
    state: AppState,
    entryId: String,
    shortcuts: EntryReaderShortcuts,
) {
    var entry by remember { mutableStateOf<EntryTable.Entry?>(null) }
    // Distinguishes "the query has not returned yet" from "the entry is gone"
    // (for example, pruned or deleted on the server while the screen was open).
    var loaded by remember { mutableStateOf(false) }

    // In-entry find state. Local because only this screen uses it.
    val searchField = rememberTextFieldState()
    val searchQuery by remember { derivedStateOf { searchField.text.toString() } }
    var currentMatch by remember { mutableStateOf(0) }

    val scrollState = rememberScrollState()
    var containerTop by remember { mutableStateOf(0f) }
    val textLayouts = remember { mutableMapOf<Int, TextLayoutResult>() }
    val textTops = remember { mutableMapOf<Int, Float>() }

    suspend fun reload() {
        val loadedEntry = state.withDb { state.db.entry.selectById(entryId) }
        val displayedEntry = if (loadedEntry != null && !loadedEntry.extRead) {
            // Search results and podcast rows open the reader directly instead
            // of going through the entries list, so mark the entry read here
            // as well.
            state.withDb { state.db.entry.updateReadAndReadSynced(entryId, true, false) }
            state.refreshUnreadCount()
            state.sync.pushInBackground()
            loadedEntry.copy(extRead = true)
        } else {
            loadedEntry
        }
        entry = displayedEntry
        // Publish what the app bar needs to render and perform this entry's
        // actions.
        state.entryTitle = displayedEntry?.title.orEmpty()
        state.entryBookmarked = displayedEntry?.extBookmarked ?: false
        state.entryRead = displayedEntry?.extRead ?: false
        val links = state.withDb { state.db.link.selectByEntryId(entryId) }
        state.entryHref = links.firstOrNull {
            it.rel == AtomLinkRel.Alternate && it.type?.startsWith("text/html") == true
        }?.href ?: links.firstOrNull { it.rel == AtomLinkRel.Alternate }?.href
        state.entryFeedTitle = state.withDb {
            displayedEntry?.let { state.db.feed.selectById(it.feedId)?.title }
        } ?: ""
        loaded = true
    }

    val scope = rememberCoroutineScope()
    val arrowScrollStep = with(LocalDensity.current) { ArrowScrollStep.toPx() }
    DisposableEffect(shortcuts, scrollState, scope, arrowScrollStep) {
        fun pageStep(): Float =
            (scrollState.viewportSize - arrowScrollStep).coerceAtLeast(arrowScrollStep)
        shortcuts.scrollUp = {
            scope.launch { scrollState.animateScrollBy(-arrowScrollStep) }
        }
        shortcuts.scrollDown = {
            scope.launch { scrollState.animateScrollBy(arrowScrollStep) }
        }
        shortcuts.pageUp = {
            scope.launch { scrollState.animateScrollBy(-pageStep()) }
        }
        shortcuts.pageDown = {
            scope.launch { scrollState.animateScrollBy(pageStep()) }
        }
        onDispose { shortcuts.clear() }
    }

    LaunchedEffect(entryId) {
        entry = null
        loaded = false
        // Anything fetched or written belongs to the entry that was open, not
        // this one.
        state.clearEntryOverrides()
        state.entryTitle = ""
        state.entryFeedTitle = ""
        state.entryHref = null
        state.entryBookmarked = false
        state.entryRead = false
        reload()
    }

    // Clear the find state when switching entries or closing the bar.
    LaunchedEffect(entryId, state.entrySearchVisible) {
        searchField.setTextAndPlaceCursorAtEnd("")
        currentMatch = 0
    }

    // The app bar owns the find bar's visibility; hide it when this screen leaves.
    DisposableEffect(Unit) {
        onDispose {
            state.entrySearchVisible = false
            state.clearEntryOverrides()
        }
    }

    val current = entry
    if (current == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (loaded) {
                Text(
                    text = stringResource(Res.string.cannot_find_entry_with_id_s, entryId),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                CircularProgressIndicator()
            }
        }
        return
    }

    val body = current.contentText?.takeIf { it.isNotBlank() } ?: current.summary.orEmpty()
    // The experimental actions replace the feed's own body: the report (a
    // researched summary) wins over the fetched full text, and both are Markdown.
    val override = state.entryReport ?: state.entryFullText
    // Relative image sources are resolved against the article URL, so the memo
    // key has to include it.
    val blocks = remember(current.id, body, state.entryHref, override) {
        if (override != null) {
            parseMarkdownBlocks(override, state.entryHref, current.title)
        } else {
            parseEntryBlocks(body, state.entryHref)
        }
    }
    LaunchedEffect(blocks) {
        textLayouts.clear()
        textTops.clear()
    }

    // Find matches live inside prose (paragraphs and headings); images are skipped.
    val matchesByBlock = remember(blocks, searchQuery) {
        blocks.map { block ->
            if (block is EntryBlock.Prose) findMatches(block.text, searchQuery) else emptyList()
        }
    }
    val totalMatches = matchesByBlock.sumOf { it.size }
    // Global match order -> (block index, local index, range), matching the
    // highlight order in the rendered paragraphs.
    val globalMatches = remember(matchesByBlock) {
        buildList {
            matchesByBlock.forEachIndexed { blockIndex, ranges ->
                ranges.forEachIndexed { localIndex, range ->
                    add(Triple(blockIndex, localIndex, range))
                }
            }
        }
    }

    LaunchedEffect(searchQuery) { currentMatch = 0 }
    LaunchedEffect(totalMatches) { if (currentMatch >= totalMatches) currentMatch = 0 }

    val matchStyle = SpanStyle(
        background = MaterialTheme.colorScheme.primaryContainer,
        color = MaterialTheme.colorScheme.onPrimaryContainer,
    )
    val currentStyle = SpanStyle(
        background = MaterialTheme.colorScheme.primary,
        color = MaterialTheme.colorScheme.onPrimary,
    )
    val linkStyle = SpanStyle(
        color = MaterialTheme.colorScheme.primary,
        textDecoration = TextDecoration.Underline,
    )

    // The reader's body text size is configurable; the line height keeps the
    // theme's 1.5 ratio so paragraphs do not crowd together as the text grows.
    val bodyFontSize = state.conf.entryBodyFontSize
    val bodyStyle = MaterialTheme.typography.bodyLarge.copy(
        fontSize = bodyFontSize.sp,
        lineHeight = (bodyFontSize * 1.5f).sp,
    )

    // Scroll the current match into view. Each paragraph's layout and its
    // root-relative top let us land on the right position in the scroll content.
    LaunchedEffect(globalMatches, currentMatch) {
        val (blockIndex, _, range) = globalMatches.getOrNull(currentMatch) ?: return@LaunchedEffect
        val layout = textLayouts[blockIndex] ?: return@LaunchedEffect
        val top = textTops[blockIndex] ?: return@LaunchedEffect
        val target = (top - containerTop) + scrollState.value +
            layout.getBoundingBox(range.first).top - WithMargin
        scrollState.animateScrollTo(target.toInt().coerceIn(0, scrollState.maxValue))
    }

    Column(Modifier.fillMaxSize().testTag(TestTags.ENTRY_READER)) {
        if (state.entrySearchVisible) {
            // Centred to the same measure as the prose it searches.
            Box(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                contentAlignment = Alignment.TopCenter,
            ) {
                EntrySearchBar(
                    queryState = searchField,
                    matchCount = totalMatches,
                    currentMatch = if (totalMatches == 0) 0 else currentMatch + 1,
                    onPrev = {
                        if (totalMatches > 0) {
                            currentMatch = (currentMatch - 1 + totalMatches) % totalMatches
                        }
                    },
                    onNext = {
                        if (totalMatches > 0) currentMatch = (currentMatch + 1) % totalMatches
                    },
                    onClose = { state.entrySearchVisible = false },
                    modifier = Modifier.widthIn(max = ReadingWidth),
                )
            }
        }

        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val sidePadding = ((maxWidth - ReadingWidth) / 2).coerceAtLeast(0.dp)
            SelectionContainer {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(scrollState),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = sidePadding)
                            .onGloballyPositioned { containerTop = it.positionInRoot().y }
                            .padding(horizontal = 24.dp, vertical = 24.dp),
                    ) {
                        Text(
                            current.title,
                            style = MaterialTheme.typography.headlineSmall,
                            modifier = Modifier.testTag(TestTags.ENTRY_TITLE),
                        )
                        Spacer(Modifier.height(6.dp))

                        val meta = metaLine(
                            current.authorName.takeIf { state.conf.showAuthorName }.orEmpty(),
                            formatLocalizedDate(current.published, state.conf.language),
                        )
                        Text(
                            meta,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        Spacer(Modifier.height(16.dp))
                        if (state.entryFullTextLoading || state.entryReportLoading) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Spacer(Modifier.height(16.dp))
                        }
                        (state.entryReportError ?: state.entryFullTextError)?.let { error ->
                            Text(
                                text = error,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Spacer(Modifier.height(16.dp))
                        }
                        if (blocks.isEmpty()) {
                            Text(stringResource(Res.string.no_content), style = MaterialTheme.typography.bodyMedium)
                        } else {
                            blocks.forEachIndexed { blockIndex, block ->
                                if (blockIndex > 0) {
                                    // A heading needs more air above it than the gap
                                    // that separates two paragraphs.
                                    Spacer(
                                        Modifier.height(
                                            if (block is EntryBlock.Heading) {
                                                HeadingSpacing
                                            } else {
                                                BlockSpacing
                                            },
                                        ),
                                    )
                                }
                                when (block) {
                                    is EntryBlock.Prose -> {
                                        val localMatches = matchesByBlock[blockIndex]
                                        val currentLocal = globalMatches.getOrNull(currentMatch)
                                            ?.takeIf { it.first == blockIndex }
                                            ?.second
                                            ?: -1
                                        val annotated = paragraphAnnotatedString(
                                            text = block.text,
                                            links = block.links,
                                            matches = localMatches,
                                            currentMatch = currentLocal,
                                            matchStyle = matchStyle,
                                            currentStyle = currentStyle,
                                            linkStyle = linkStyle,
                                            resolveUrl = { resolveLink(it, state.entryHref) },
                                            onOpenLink = {
                                                state.platform.openUrl(
                                                    it,
                                                    state.conf.useBuiltInBrowser,
                                                )
                                            },
                                        )
                                        Text(
                                            text = annotated,
                                            style = when (block) {
                                                is EntryBlock.Heading ->
                                                    headingStyle(block.level, bodyFontSize)
                                                is EntryBlock.Paragraph -> bodyStyle
                                            },
                                            onTextLayout = { textLayouts[blockIndex] = it },
                                            modifier = Modifier.onGloballyPositioned {
                                                textTops[blockIndex] = it.positionInRoot().y
                                            },
                                        )
                                    }

                                    is EntryBlock.Image -> EntryImage(block)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Keep a little space above the scrolled-to match. */
private const val WithMargin = 24f

/** How far one press of the Up/Down arrow keys scrolls the reader. */
private val ArrowScrollStep = 64.dp

private val BlockSpacing = 16.dp

/** Space above a section heading, so sections read as sections. */
private val HeadingSpacing = 28.dp

/**
 * A heading's style, scaled from the reader's configured body size rather than
 * taken from the theme: headings have to grow with the text they introduce, and
 * flattening them to the body style is what made them indistinguishable.
 */
private fun headingStyle(level: Int, bodyFontSize: Int): TextStyle {
    val scale = when (level) {
        1 -> 1.75f
        2 -> 1.5f
        3 -> 1.3f
        4 -> 1.15f
        else -> 1.05f
    }
    val fontSize = bodyFontSize * scale
    return TextStyle(
        fontSize = fontSize.sp,
        lineHeight = (fontSize * 1.25f).sp,
        fontWeight = FontWeight.SemiBold,
    )
}

/** The prose measure; matches the app's other screens so long lines stay readable. */
private val ReadingWidth = 720.dp

@Composable
private fun EntryImage(block: EntryBlock.Image) {
    // Aspect ratio is unknown until the picture loads; assume 16:9 in the
    // meantime, then snap to the real ratio so nothing is cropped or letterboxed.
    var aspectRatio by remember(block.url) { mutableStateOf<Float?>(null) }

    Column(Modifier.fillMaxWidth()) {
        RetryingAsyncImage(
            model = proxiedUrl(block.url),
            contentDescription = block.caption,
            contentScale = ContentScale.FillWidth,
            onSuccess = { success ->
                val image = success.result.image
                if (image.width > 0 && image.height > 0) {
                    aspectRatio = image.width.toFloat() / image.height.toFloat()
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio ?: (16f / 9f))
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        block.caption?.let { caption ->
            Spacer(Modifier.height(4.dp))
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun EntrySearchBar(
    queryState: TextFieldState,
    matchCount: Int,
    currentMatch: Int,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            state = queryState,
            placeholder = { Text(stringResource(Res.string.find_in_page)) },
            lineLimits = TextFieldLineLimits.SingleLine,
            modifier = Modifier.weight(1f).testTag(TestTags.ENTRY_FIND_FIELD),
        )
        Text(
            text = stringResource(Res.string.find_match_n_of_n, currentMatch, matchCount),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        IconButton(onClick = onPrev, enabled = matchCount > 0) {
            MaterialSymbol(
                MaterialSymbols.ArrowBack,
                contentDescription = stringResource(Res.string.previous_match),
            )
        }
        IconButton(onClick = onNext, enabled = matchCount > 0) {
            MaterialSymbol(
                glyph = MaterialSymbols.ArrowBack,
                contentDescription = stringResource(Res.string.next_match),
                modifier = Modifier.rotate(180f),
            )
        }
        IconButton(onClick = onClose) {
            MaterialSymbol(
                MaterialSymbols.Close,
                contentDescription = stringResource(Res.string.close_search),
            )
        }
    }
}
