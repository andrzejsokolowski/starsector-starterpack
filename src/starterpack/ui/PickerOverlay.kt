package starterpack.ui

import com.fs.starfarer.api.Global
import com.fs.starfarer.api.ui.Alignment
import com.fs.starfarer.api.ui.CustomPanelAPI
import com.fs.starfarer.api.ui.ScrollPanelAPI
import com.fs.starfarer.api.ui.TextFieldAPI
import com.fs.starfarer.api.ui.TooltipMakerAPI
import com.fs.starfarer.api.ui.UIPanelAPI
import com.fs.starfarer.api.util.Misc
import starterpack.catalog.CatalogEntry
import starterpack.uiframework.CustomPanel
import starterpack.uiframework.Font
import starterpack.uiframework.TooltipMakerPanel
import starterpack.uiframework.anchorInTopLeftOfParent
import starterpack.uiframework.clearChildren
import starterpack.uiframework.getFontPath
import kotlin.math.max

/**
 * The modal "choose one of these" list: a search box over a scrolling set of rows.
 *
 * ## Why it is capped rather than virtualised
 *
 * The biggest list here is every mountable weapon in the install -- about 1,800 entries on a heavy
 * mod list. Building 1,800 rows is not viable, and a pooled/rebound row set (the approach a browsing
 * UI needs) is a lot of machinery for a list you are meant to *leave* within a few keystrokes. So the
 * list shows the first [MAX_ROWS] matches and says how many it is hiding: with a search box in front
 * of it, anything you are actually looking for is two or three characters away, and the hidden count
 * tells you when you have not narrowed enough rather than silently lying about the catalogue.
 *
 * ## What a row shows
 *
 * The thing's picture, its name on the button that picks it, then its type, a detail, its ordnance
 * cost and the mod it comes from, each in its own column so a list can be read down. The full
 * details, with the game's description, are in the hover box. When the list falls into a few
 * groups (hull sizes, weapon sizes) a row of filter buttons sits above it.
 */
object PickerOverlay {

    private const val PAD = 16f
    private const val HEADER_H = 30f
    private const val SEARCH_H = 26f
    private const val CHIPS_H = 32f
    private const val FOOTER_H = 26f
    private const val ROW_H = 24f
    private const val ICON_ROW_H = 34f
    private const val BIG_ICON_ROW_H = 46f
    private const val SCROLL_STEP = 92f
    private const val TOOLTIP_W = 340f

    /** How many matching rows are drawn. Beyond this the footer tells you to narrow the search. */
    private const val MAX_ROWS = 150

    /** The order filter buttons are shown in, where the groups have a natural one. */
    private val GROUP_ORDER = listOf(
        "Frigate", "Destroyer", "Cruiser", "Capital", "Small", "Medium", "Large", "Listed", "Hidden",
    )

    private var listHost: CustomPanelAPI? = null
    private var chipHost: CustomPanelAPI? = null
    private var footerHost: CustomPanelAPI? = null
    private var searchField: TextFieldAPI? = null

    private var listWidth = 0f
    private var listHeight = 0f

    private var all: List<CatalogEntry> = emptyList()
    private var shown: List<CatalogEntry> = emptyList()
    private var currentId: String? = null
    private var onPick: ((CatalogEntry) -> Unit)? = null
    private var bigPictures = false

    /** The groups offered as filter buttons, and the one picked (null shows everything). */
    private var groups: List<String> = emptyList()
    private var group: String? = null
    private var groupChanged = false

    private var lastQuery: String? = null
    private var scroller: ScrollPanelAPI? = null
    private var scrollContentHeight = 0f

    fun create(
        host: UIPanelAPI,
        width: Float,
        height: Float,
        title: String,
        entries: List<CatalogEntry>,
        currentId: String?,
        bigPictures: Boolean,
        onPick: (CatalogEntry) -> Unit,
    ): CustomPanelAPI {
        reset()
        all = entries
        this.currentId = currentId
        this.onPick = onPick
        this.bigPictures = bigPictures
        groups = groupsOf(entries)

        val innerWidth = width - PAD * 2
        val chipsH = if (groups.isEmpty()) 0f else CHIPS_H
        listWidth = innerWidth
        listHeight = height - PAD * 2 - HEADER_H - SEARCH_H - chipsH - FOOTER_H

        val panel = host.CustomPanel(width, height) { plugin ->
            // Fully opaque and full-size: this is what makes the picker modal. Every click while it
            // is open lands here rather than on the editor row that opened it.
            plugin.renderBelow { alpha -> drawBackdrop(plugin.customPanel, alpha, dim = 0.18f) }
            plugin.onScroll { event ->
                val active = scroller ?: return@onScroll
                val step = if (event.eventValue > 0) -SCROLL_STEP else SCROLL_STEP
                val maxOffset = max(0f, scrollContentHeight - listHeight)
                active.yOffset = (active.yOffset + step).coerceIn(0f, maxOffset)
            }

            CustomPanel(innerWidth, HEADER_H) {
                TooltipMakerPanel(innerWidth, HEADER_H) {
                    addSectionHeading(title, Alignment.MID, 0f)
                }
            }.anchorInTopLeftOfParent(PAD, PAD)

            val searchLabelW = 70f
            val cancelW = 110f
            CustomPanel(innerWidth, SEARCH_H) {
                CustomPanel(searchLabelW, SEARCH_H) {
                    TooltipMakerPanel(searchLabelW, SEARCH_H) { addPara("Search", Misc.getGrayColor(), 4f) }
                }.anchorInTopLeftOfParent(0f, 0f)
                val fieldW = innerWidth - searchLabelW - cancelW - 8f
                CustomPanel(fieldW, SEARCH_H) {
                    TooltipMakerPanel(fieldW, SEARCH_H) {
                        searchField = addTextField(fieldW, SEARCH_H, getFontPath(Font.VICTOR_14), 0f).apply {
                            maxChars = 48
                            // Focus follows the picker opening: you came here to search, so the very
                            // next keystroke should be a search rather than a click.
                            runCatching { grabFocus(false) }
                        }
                    }
                }.anchorInTopLeftOfParent(searchLabelW, 0f)
                plainButton(innerWidth - cancelW, 0f, cancelW, SEARCH_H, "CANCEL", DANGER) {
                    SetupPanel.closePicker()
                }
            }.anchorInTopLeftOfParent(PAD, PAD + HEADER_H)

            if (groups.isNotEmpty()) {
                chipHost = CustomPanel(innerWidth, CHIPS_H) {}
                    .also { it.anchorInTopLeftOfParent(PAD, PAD + HEADER_H + SEARCH_H) }
            }

            listHost = CustomPanel(innerWidth, listHeight) {}
                .also { it.anchorInTopLeftOfParent(PAD, PAD + HEADER_H + SEARCH_H + chipsH) }

            footerHost = CustomPanel(innerWidth, FOOTER_H) {}
                .also { it.anchorInTopLeftOfParent(PAD, PAD + HEADER_H + SEARCH_H + chipsH + listHeight) }
        }
        panel.anchorInTopLeftOfParent(0f, 0f)

        buildChips()
        refilter("")
        return panel
    }

    /**
     * The values worth a filter button: the entries' first detail (hull size, weapon size), when
     * there are between two and eight of them. A list with one group, or dozens, gets no buttons.
     */
    private fun groupsOf(entries: List<CatalogEntry>): List<String> {
        val found = entries.map { it.primary }.filter { it.isNotBlank() && it != "-" }.distinct()
        // A short list needs no filter, and its groups are often not groups at all.
        if (entries.size < 12 || found.size !in 2..8 || found.any { it.length > 18 }) return emptyList()
        return found.sortedWith(compareBy({ GROUP_ORDER.indexOf(it).let { i -> if (i < 0) 99 else i } }, { it }))
    }

    private fun buildChips() {
        val host = chipHost ?: return
        host.clearChildren()
        val labels = listOf<String?>(null) + groups
        val gap = 4f
        val each = minOf(170f, (listWidth - gap * (labels.size - 1)) / labels.size)
        var x = 0f
        for (value in labels) {
            val count = if (value == null) all.size else all.count { it.primary == value }
            host.tabButton(x, 4f, each, CHIPS_H - 8f, "${value ?: "All"} ($count)", group == value) {
                // Acted on in tick(): rebuilding the buttons from inside one of their own clicks
                // would pull the button out from under the click.
                group = value
                groupChanged = true
            }
            x += each + gap
        }
    }

    fun reset() {
        listHost = null
        chipHost = null
        footerHost = null
        searchField = null
        all = emptyList()
        shown = emptyList()
        currentId = null
        onPick = null
        bigPictures = false
        groups = emptyList()
        group = null
        groupChanged = false
        lastQuery = null
        scroller = null
        scrollContentHeight = 0f
    }

    /** Driven from [SetupPanel.tick]; the picker has no plugin advance of its own. */
    fun tick() {
        val field = searchField ?: return
        val query = field.text.orEmpty().trim()
        if (groupChanged) {
            groupChanged = false
            buildChips()
            refilter(query)
        } else if (query != lastQuery) {
            refilter(query)
        }
    }

    private fun refilter(query: String) {
        lastQuery = query
        val terms = query.lowercase().split(' ').filter { it.isNotBlank() }
        val wanted = group
        val matches = all.filter { (wanted == null || it.primary == wanted) && (terms.isEmpty() || it.matches(terms)) }
        shown = matches.take(MAX_ROWS)
        buildList(matches.size)
    }

    private fun buildList(totalMatches: Int) {
        val host = listHost ?: return
        host.clearChildren()

        val pictures = all.any { it.sprite.isNotBlank() }
        val rowH = when {
            !pictures -> ROW_H
            bigPictures -> BIG_ICON_ROW_H
            else -> ICON_ROW_H
        }
        val rowWidth = listWidth - 20f
        val pictureW = if (pictures) rowH + 8f else 0f
        val showOp = all.any { it.opCost > 0f }
        val opW = if (showOp) 80f else 0f
        val modW = (rowWidth * 0.2f).coerceIn(150f, 280f)
        val typeW = (rowWidth * 0.12f).coerceIn(110f, 170f)
        val nameW = (rowWidth * 0.3f).coerceIn(220f, 440f)
        val detailW = (rowWidth - pictureW - nameW - typeW - opW - modW - 32f).coerceAtLeast(60f)
        val textPad = (rowH - 18f) / 2f

        val element = host.scrollingElement(listWidth, listHeight) {
            setForceProcessInput(true)
            if (shown.isEmpty()) {
                addPara("Nothing matches that.", Misc.getGrayColor(), 8f)
                return@scrollingElement
            }
            for (entry in shown) {
                val row = Global.getSettings().createCustom(rowWidth, rowH, null)
                if (pictures) row.spriteBox(0f, 0f, rowH, rowH, entry.sprite, framed = bigPictures)

                var x = pictureW
                val button = row.tabButton(
                    x, (rowH - 24f) / 2f, nameW, 24f,
                    fit(entry.name, nameW - 24f), entry.id == currentId, leftAlign = true,
                ) {
                    val callback = onPick
                    SetupPanel.closePicker()
                    callback?.invoke(entry)
                }
                // Registered, not built: the engine only runs this body when the cursor lands on the
                // row, so the big picture is never loaded for the rows you did not look at.
                button?.entryTooltip(entry, TOOLTIP_W, TooltipMakerAPI.TooltipLocation.RIGHT)
                x += nameW + 12f

                fun cell(width: Float, text: String, color: java.awt.Color) {
                    if (text.isNotBlank() && text != "-") {
                        row.CustomPanel(width, rowH) {
                            TooltipMakerPanel(width, rowH) { addPara(fit(text, width - 6f), color, textPad) }
                        }.anchorInTopLeftOfParent(x, 0f)
                    }
                    x += width + 6f
                }
                cell(typeW, entry.primary, Misc.getBasePlayerColor())
                cell(detailW, entry.secondary, Misc.getTextColor())
                if (showOp) cell(opW, if (entry.opCost > 0f) "${formatOp(entry.opCost)} OP" else "", Misc.getHighlightColor())
                cell(modW, entry.sourceMod, Misc.getGrayColor())

                addCustom(row, 2f)
            }
        }

        scrollContentHeight = runCatching { element.heightSoFar }.getOrDefault(listHeight)
        scroller = runCatching { element.externalScroller }.getOrNull()
        scroller?.yOffset = 0f

        buildFooter(totalMatches)
    }

    private fun buildFooter(totalMatches: Int) {
        val host = footerHost ?: return
        host.clearChildren()
        host.TooltipMakerPanel(listWidth, FOOTER_H) {
            if (totalMatches > shown.size) {
                addPara(
                    "Showing %s of %s matches -- type to narrow it down.",
                    0f, Misc.getHighlightColor(),
                    shown.size.toString(), totalMatches.toString(),
                )
            } else {
                addPara(
                    "%s of %s entries   |   click one to choose it, Escape to cancel",
                    0f, Misc.getHighlightColor(),
                    shown.size.toString(), all.size.toString(),
                )
            }
        }
    }

    /**
     * Shortens a label to fit the row, measured rather than guessed.
     *
     * Victor is not monospaced, so a character count is not a width. This asks the element that will
     * draw the text how wide it actually is, then converges in a couple of steps from a proportional
     * first guess instead of calling `computeStringWidth` once per character.
     */
    private fun TooltipMakerAPI.fit(text: String, maxWidth: Float): String {
        if (text.isEmpty()) return text
        val full = runCatching { computeStringWidth(text) }.getOrDefault(0f)
        if (full <= maxWidth || full <= 0f) return text
        var keep = (text.length * maxWidth / full).toInt().coerceIn(1, text.length)
        while (keep > 1 && runCatching { computeStringWidth(text.take(keep) + "...") }
                .getOrDefault(0f) > maxWidth
        ) {
            keep--
        }
        return text.take(keep).trimEnd() + "..."
    }
}
