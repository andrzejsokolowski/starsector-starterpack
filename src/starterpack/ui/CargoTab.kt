package starterpack.ui

import com.fs.starfarer.api.ui.Alignment
import com.fs.starfarer.api.ui.CustomPanelAPI
import com.fs.starfarer.api.ui.TooltipMakerAPI
import com.fs.starfarer.api.util.Misc
import starterpack.catalog.Catalog
import starterpack.catalog.CatalogKind
import starterpack.model.SpecialItem

/**
 * What lands in the hold: commodities, loose weapons, fighter LPCs, hullmod blueprints and special
 * items.
 *
 * Each kind is its own list with the item's icon in front of its name, and the lists sit side by
 * side so the whole hold is on screen at once. A cargo entry has nothing to edit beyond its
 * quantity, so a row is an icon, a name and a number.
 */
object CargoTab {

    private const val COLUMN_GAP = 16f
    private const val ROW_H = 24f

    /** What a row needs besides its label: steppers, the number field, the remove cross and gaps. */
    private const val CONTROLS_W = 176f

    /** Steps chosen per kind: you buy supplies by the hundred and AI cores one at a time. */
    private const val COMMODITY_STEP = 50
    private const val ITEM_STEP = 1

    /** Special items that are nothing without a second id: which ship, weapon or hullmod they are for. */
    private val NEEDS_DATA = setOf("Blueprint (any)", "Hullmod spec", "-")

    fun build(host: CustomPanelAPI, width: Float, height: Float) {
        host.scrollRegion(0f, 0f, width, height, "cargo.body") { body(width - 24f) }
    }

    private fun TooltipMakerAPI.body(inner: Float) {
        val template = SetupPanel.template ?: return
        val cargo = template.cargo

        addPara(
            "Added to your cargo when a new game starts. The TEMPLATES tab decides if the cargo you " +
                "would normally start with is removed first.",
            Misc.getGrayColor(), 0f,
        )

        val commodities: TooltipMakerAPI.(Float) -> Unit = { w ->
            stockSection(
                w, "Commodities", CatalogKind.COMMODITY,
                rows = cargo.commodities.map { (id, quantity) -> id to quantity.toInt() },
                max = 1_000_000, step = COMMODITY_STEP,
                addLabel = "+ Add a commodity",
                onSet = { id, value -> cargo.commodities[id] = value.toFloat() },
                onRemove = { id -> cargo.commodities.remove(id) },
                onAdd = { id -> cargo.commodities.putIfAbsent(id, 100f) },
            )
        }
        val weapons: TooltipMakerAPI.(Float) -> Unit = { w ->
            stockSection(
                w, "Weapons", CatalogKind.WEAPON,
                rows = cargo.weapons.map { (id, count) -> id to count },
                max = 9_999, step = ITEM_STEP,
                addLabel = "+ Add a weapon",
                onSet = { id, value -> cargo.weapons[id] = value },
                onRemove = { id -> cargo.weapons.remove(id) },
                onAdd = { id -> cargo.weapons.putIfAbsent(id, 1) },
            )
        }
        val fighters: TooltipMakerAPI.(Float) -> Unit = { w ->
            stockSection(
                w, "Fighter wings", CatalogKind.FIGHTER,
                rows = cargo.fighters.map { (id, count) -> id to count },
                max = 9_999, step = ITEM_STEP,
                addLabel = "+ Add a fighter wing",
                onSet = { id, value -> cargo.fighters[id] = value },
                onRemove = { id -> cargo.fighters.remove(id) },
                onAdd = { id -> cargo.fighters.putIfAbsent(id, 1) },
            )
        }
        val hullMods: TooltipMakerAPI.(Float) -> Unit = { w ->
            stockSection(
                w, "Hullmods to learn", CatalogKind.HULLMOD,
                rows = cargo.hullModSpecs.map { (id, count) -> id to count },
                max = 999, step = ITEM_STEP,
                addLabel = "+ Add a hullmod to learn",
                addHint = "The item you use to learn a hullmod. It does not put the hullmod on a " +
                    "ship: that is done per ship on the SHIPS tab.",
                onSet = { id, value -> cargo.hullModSpecs[id] = value },
                onRemove = { id -> cargo.hullModSpecs.remove(id) },
                onAdd = { id -> cargo.hullModSpecs.putIfAbsent(id, 1) },
            )
        }
        val specials: TooltipMakerAPI.(Float) -> Unit = { w -> specialSection(w) }

        // Three lists across on a wide window, two on a narrow one, and one below the other when
        // even that would squeeze the names.
        val layout: List<List<TooltipMakerAPI.(Float) -> Unit>> = when {
            inner >= 1250f -> listOf(listOf(commodities), listOf(weapons, fighters), listOf(hullMods, specials))
            inner >= 820f -> listOf(listOf(commodities, hullMods), listOf(weapons, fighters, specials))
            else -> listOf(listOf(commodities, weapons, fighters, hullMods, specials))
        }
        val columnW = (inner - COLUMN_GAP * (layout.size - 1)) / layout.size
        columns(12f, COLUMN_GAP, layout.map { sections ->
            flowColumn(columnW) {
                for ((index, section) in sections.withIndex()) {
                    if (index > 0) addSpacer(14f)
                    section(columnW)
                }
            }
        })

        addSpacer(20f)
    }

    /** One list: heading with a count, a row per item, an add button. */
    private fun TooltipMakerAPI.stockSection(
        width: Float,
        title: String,
        kind: CatalogKind,
        rows: List<Pair<String, Int>>,
        max: Int,
        step: Int,
        addLabel: String,
        addHint: String? = null,
        onSet: (String, Int) -> Unit,
        onRemove: (String) -> Unit,
        onAdd: (String) -> Unit,
    ) {
        addSectionHeading("$title (${rows.size})", Alignment.MID, 0f)
        if (rows.isEmpty()) addPara("None", Misc.getGrayColor(), 4f)
        for ((id, quantity) in rows) {
            val entry = Catalog.lookup(kind, id)
            addCustom(intRowPanel(
                entry?.name ?: id, quantity, width, SetupPanel.bindings,
                min = 0, max = max, step = step, labelWidth = width - CONTROLS_W,
                height = ROW_H, icon = entry?.sprite.orEmpty(),
                onStepped = { SetupPanel.markDirty() },
                onRemove = { SetupPanel.edit { onRemove(id) } },
            ) { value ->
                onSet(id, value)
                SetupPanel.markSaveNeeded()
            }, 3f)
        }
        addRowButton(width, addLabel, kind, addHint) { id -> SetupPanel.edit { onAdd(id) } }
    }

    /**
     * Special items. A blueprint or a hullmod spec is for one particular thing, named by an id in
     * a second box; AI cores and colony items have no such box, so they do not get an empty one.
     */
    private fun TooltipMakerAPI.specialSection(width: Float) {
        val cargo = SetupPanel.template?.cargo ?: return
        addSectionHeading("Special items (${cargo.specials.size})", Alignment.MID, 0f)
        if (cargo.specials.isEmpty()) addPara("None", Misc.getGrayColor(), 4f)
        for (item in ArrayList(cargo.specials)) {
            val entry = Catalog.lookup(CatalogKind.SPECIAL_ITEM, item.id)
            addCustom(intRowPanel(
                entry?.name ?: item.id, item.quantity, width, SetupPanel.bindings,
                min = 0, max = 999, step = ITEM_STEP, labelWidth = width - CONTROLS_W,
                height = ROW_H, icon = entry?.sprite.orEmpty(),
                onStepped = { SetupPanel.markDirty() },
                onRemove = { SetupPanel.edit { cargo.specials.remove(item) } },
            ) { value ->
                item.quantity = value
                SetupPanel.markSaveNeeded()
            }, 3f)
            if (item.data.isNotBlank() || entry == null || entry.primary in NEEDS_DATA) {
                textRow("      for (id)", item.data, width, SetupPanel.bindings, labelWidth = 110f, pad = 2f) { text ->
                    item.data = text.trim()
                    SetupPanel.markSaveNeeded()
                }
            }
        }
        addRowButton(
            width, "+ Add a special item", CatalogKind.SPECIAL_ITEM,
            "AI cores, colony items and blueprints. A blueprint needs the id of the ship, weapon or " +
                "fighter it is for, typed in the box under it.",
        ) { id ->
            SetupPanel.edit { cargo.specials += SpecialItem(id = id, quantity = 1) }
        }
    }

    /**
     * The "Add a …" button under each section.
     *
     * Entries already in the list are filtered out of the picker: adding a duplicate would either be
     * a no-op or silently overwrite the quantity you set, and neither reads as an answer to the
     * click.
     */
    private fun TooltipMakerAPI.addRowButton(
        inner: Float,
        label: String,
        kind: CatalogKind,
        hint: String? = null,
        onPick: (String) -> Unit,
    ) {
        buttons(inner, 22f, 4f, listOf(
            RowButton(label, tooltip = hint) {
                SetupPanel.openPicker(label.removePrefix("+ "), Catalog.entries(kind).filter { !alreadyHas(kind, it.id) }) {
                    onPick(it.id)
                }
            },
        ))
    }

    private fun alreadyHas(kind: CatalogKind, id: String): Boolean {
        val cargo = SetupPanel.template?.cargo ?: return false
        return when (kind) {
            CatalogKind.COMMODITY -> cargo.commodities.containsKey(id)
            CatalogKind.WEAPON -> cargo.weapons.containsKey(id)
            CatalogKind.FIGHTER -> cargo.fighters.containsKey(id)
            CatalogKind.HULLMOD -> cargo.hullModSpecs.containsKey(id)
            // Special items can legitimately repeat with different data (two ship blueprints), so
            // they are never filtered out.
            else -> false
        }
    }
}
