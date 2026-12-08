package starterpack.ui

import com.fs.starfarer.api.Global
import com.fs.starfarer.api.ui.Alignment
import com.fs.starfarer.api.ui.CustomPanelAPI
import com.fs.starfarer.api.ui.TooltipMakerAPI
import com.fs.starfarer.api.util.Misc
import starterpack.catalog.Catalog
import starterpack.catalog.CatalogKind
import starterpack.model.Hotbar

/**
 * The ability hotbar: five bars of ten slots, matching the game's own layout.
 *
 * One bar is shown at a time, as ten slots side by side with the abilities' icons, because that is
 * how the game shows it.
 *
 * Slotting an ability here also *teaches* it. The two are separate in the file format, but making
 * them separate in the UI would mean a hotbar full of abilities that silently do nothing, which is
 * the single most confusing thing this tab could do.
 */
object HotbarTab {

    private const val TILE_GAP = 6f
    private const val ICON = 64f

    /** The type abilities.csv gives an ability that is switched on and off rather than fired. */
    private const val TOGGLE_TYPE = "TOGGLE"

    fun build(host: CustomPanelAPI, width: Float, height: Float) {
        host.scrollRegion(0f, 0f, width, height, "hotbar.body") { body(width - 24f) }
    }

    private fun TooltipMakerAPI.body(inner: Float) {
        val template = SetupPanel.template ?: return
        val hotbar = template.hotbar

        addPara(
            "Every ability you put here is also taught to your character.",
            Misc.getGrayColor(), 0f,
        )

        // --- Bar selector ---
        buttons(minOf(inner, 900f), 26f, 8f, (0 until Hotbar.BARS).map { barIndex ->
            val filled = hotbar.slots[barIndex].count { it != null }
            RowButton(
                label = "Bar ${barIndex + 1}${if (filled > 0) "  ($filled)" else ""}",
                toggle = true,
                active = barIndex == SetupPanel.hotbarBar,
            ) {
                SetupPanel.hotbarBar = barIndex
                SetupPanel.markDirty()
            }
        })

        // --- Slots ---
        val bar = SetupPanel.hotbarBar.coerceIn(0, Hotbar.BARS - 1)
        val abilities = Catalog.entries(CatalogKind.ABILITY)
        if (abilities.isEmpty()) {
            addPara(
                "No abilities could be read from the game's data files, so there is nothing to assign.",
                DANGER, 8f,
            )
            return
        }

        // The ten slots side by side, the way the game draws its bar. Two rows of five on a
        // window too narrow for ten.
        val perRow = if (inner >= 1100f) Hotbar.SLOTS_PER_BAR else Hotbar.SLOTS_PER_BAR / 2
        val tileW = minOf(150f, (inner - TILE_GAP * (perRow - 1)) / perRow)
        for (rowStart in 0 until Hotbar.SLOTS_PER_BAR step perRow) {
            columns(12f, TILE_GAP, (rowStart until rowStart + perRow).map { slot ->
                flowColumn(tileW) { slotTile(tileW, hotbar, bar, slot, abilities) }
            })
        }

        // --- Behaviour ---
        checkboxRow(
            "Clear the slots I left empty (otherwise the game's own abilities stay in them)",
            hotbar.replaceExisting, minOf(inner, 900f), 22f, 16f,
        ) {
            SetupPanel.edit { hotbar.replaceExisting = !hotbar.replaceExisting }
        }
        addSpacer(20f)
    }

    /**
     * One slot: its key, the ability's icon, the ability, what the key does in hyperspace, and for
     * an ability that is switched on and off, the state the game should start in.
     */
    private fun TooltipMakerAPI.slotTile(
        width: Float,
        hotbar: Hotbar,
        bar: Int,
        slot: Int,
        abilities: List<starterpack.catalog.CatalogEntry>,
    ) {
        val assigned = hotbar.slots[bar][slot]
        val entry = assigned?.let { Catalog.lookup(CatalogKind.ABILITY, it) }

        addSectionHeading("${(slot + 1) % 10}", Alignment.MID, 0f)

        val picture = Global.getSettings().createCustom(width, ICON, null)
        picture.spriteBox((width - ICON) / 2f, 0f, ICON, ICON, entry?.sprite.orEmpty(), framed = true)
        addCustom(picture, 4f)

        addCustom(pickerRowPanel(
            "", entry?.name ?: assigned ?: "Empty", width,
            isEmpty = assigned == null,
            labelWidth = 0f,
            details = entry,
            onClear = if (assigned == null) null else ({
                SetupPanel.edit {
                    hotbar.slots[bar][slot] = null
                    // The hyperspace override is meaningless without a base ability in the slot,
                    // so clearing one clears both rather than leaving an orphan.
                    hotbar.hyperSlots[bar][slot] = null
                    forgetUnused(hotbar)
                }
            }),
        ) {
            SetupPanel.openPicker("Ability for bar ${bar + 1}, slot ${slot + 1}", abilities, assigned) { picked ->
                SetupPanel.edit {
                    hotbar.slots[bar][slot] = picked.id
                    forgetUnused(hotbar)
                }
            }
        }, 4f)

        // Everything below only makes sense once the slot holds something.
        if (assigned == null) return

        val hyper = hotbar.hyperSlots[bar][slot]
        val hyperEntry = hyper?.let { Catalog.lookup(CatalogKind.ABILITY, it) }
        addPara("In hyperspace", Misc.getGrayColor(), 6f)
        addCustom(pickerRowPanel(
            "", hyperEntry?.name ?: hyper ?: "Same", width,
            isEmpty = hyper == null,
            labelWidth = 0f,
            details = hyperEntry,
            onClear = if (hyper == null) null else ({
                SetupPanel.edit {
                    hotbar.hyperSlots[bar][slot] = null
                    forgetUnused(hotbar)
                }
            }),
        ) {
            SetupPanel.openPicker(
                "Hyperspace ability for bar ${bar + 1}, slot ${slot + 1}", abilities, hyper,
            ) { picked ->
                SetupPanel.edit { hotbar.hyperSlots[bar][slot] = picked.id }
            }
        }, 2f)

        if (entry?.primary.equals(TOGGLE_TYPE, ignoreCase = true)) {
            val state = hotbar.startOn[assigned]
            addPara("At game start", Misc.getGrayColor(), 6f)
            buttons(width, 22f, 2f, listOf(
                RowButton(
                    when (state) {
                        true -> "On"
                        false -> "Off"
                        null -> "Unchanged"
                    },
                    color = when (state) {
                        true -> GOOD
                        false -> DANGER
                        null -> Misc.getGrayColor()
                    },
                    tooltip = "Click to switch between On, Off and Unchanged. Unchanged leaves the " +
                        "ability the way the game starts it.",
                ) {
                    SetupPanel.edit {
                        when (state) {
                            null -> hotbar.startOn[assigned] = true
                            true -> hotbar.startOn[assigned] = false
                            false -> hotbar.startOn.remove(assigned)
                        }
                    }
                },
            ))
        }
    }

    /** Drops the start state of abilities that are no longer on any bar. */
    private fun forgetUnused(hotbar: Hotbar) {
        val used = hotbar.abilitiesToGrant()
        hotbar.startOn.keys.retainAll(used)
    }
}
