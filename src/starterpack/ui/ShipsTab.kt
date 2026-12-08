package starterpack.ui

import com.fs.starfarer.api.Global
import com.fs.starfarer.api.combat.ShipAPI
import com.fs.starfarer.api.combat.ShipVariantAPI
import com.fs.starfarer.api.ui.Alignment
import com.fs.starfarer.api.ui.CustomPanelAPI
import com.fs.starfarer.api.ui.TooltipMakerAPI
import com.fs.starfarer.api.util.Misc
import com.fs.starfarer.api.loading.WeaponSlotAPI
import starterpack.bench.BenchImport
import starterpack.bench.BenchState
import starterpack.catalog.Catalog
import starterpack.catalog.CatalogEntry
import starterpack.catalog.CatalogKind
import starterpack.catalog.safeBool
import starterpack.catalog.safeGet
import starterpack.model.ShipEntry
import starterpack.model.Template
import starterpack.uiframework.CustomPanel
import starterpack.uiframework.TooltipMakerPanel
import starterpack.uiframework.anchorInTopLeftOfParent
import java.awt.Color

/**
 * The fleet builder: a list of ships on the left, the selected ship's complete refit on the right.
 *
 * This is the tab the mod exists for. Everything here edits the template directly and persists on
 * each change, so there is no save step and no way to lose work by closing the window.
 */
object ShipsTab {

    private const val GAP = 12f
    private const val LIST_W = 340f
    private const val COLUMN_GAP = 16f
    private const val SLOT_LABEL_W = 200f
    private const val ROW_H = 24f
    private const val SHIP_ROW_H = 46f

    /** Below this the weapons and hullmods no longer fit side by side and are stacked instead. */
    private const val TWO_COLUMN_MIN_W = 900f

    fun build(host: CustomPanelAPI, width: Float, height: Float) {
        val rightW = width - LIST_W - GAP
        host.scrollRegion(0f, 0f, LIST_W, height, "ships.list") { buildList(LIST_W - 24f) }
        host.scrollRegion(LIST_W + GAP, 0f, rightW, height, "ships.editor") { buildEditor(rightW - 24f) }
    }

    // --- Left: the fleet -------------------------------------------------------------------------

    private fun TooltipMakerAPI.buildList(inner: Float) {
        val template = SetupPanel.template ?: return
        addSectionHeading("Fleet (${template.ships.size})", Alignment.MID, 0f)

        if (template.ships.isEmpty()) {
            addPara("No ships yet. Add one below.", Misc.getGrayColor(), 8f)
        }

        for ((index, ship) in template.ships.withIndex()) {
            shipRow(inner, ship, index == SetupPanel.selectedShip) {
                SetupPanel.selectedShip = index
                SetupPanel.markDirty()
            }
        }

        buttons(inner, 26f, 12f, listOf(
            RowButton("Add ship") {
                SetupPanel.openPicker("Choose a hull", Catalog.entries(CatalogKind.HULL), bigPictures = true) { entry ->
                    SetupPanel.edit { current ->
                        val ship = ShipEntry(hullId = entry.id)
                        // The first ship added is the one you fly; a fleet with no flagship is a
                        // broken campaign and making you tick a box for the obvious case is noise.
                        ship.flagship = current.ships.none { it.flagship }
                        current.ships += ship
                        SetupPanel.selectedShip = current.ships.size - 1
                    }
                }
            },
        ))

        val selectedIndex = SetupPanel.selectedShip
        val hasSelection = selectedIndex in template.ships.indices
        buttons(inner, 24f, 4f, listOf(
            RowButton("Up", enabled = hasSelection && selectedIndex > 0) {
                SetupPanel.edit { move(it, selectedIndex, -1) }
            },
            RowButton("Down", enabled = hasSelection && selectedIndex < template.ships.size - 1) {
                SetupPanel.edit { move(it, selectedIndex, 1) }
            },
        ))
        buttons(inner, 24f, 4f, listOf(
            RowButton("Duplicate", enabled = hasSelection) {
                SetupPanel.edit { current ->
                    val copy = current.ships[selectedIndex].copy()
                    // Two flagships is not a state the applier honours, so the copy is never one.
                    copy.flagship = false
                    current.ships.add(selectedIndex + 1, copy)
                    SetupPanel.selectedShip = selectedIndex + 1
                }
            },
            RowButton("Remove", color = DANGER, enabled = hasSelection) {
                SetupPanel.edit { current ->
                    current.ships.removeAt(selectedIndex)
                    SetupPanel.selectedShip = selectedIndex.coerceAtMost(current.ships.size - 1)
                        .coerceAtLeast(0)
                }
            },
        ))

        buildBenchSection(inner, template)
    }

    /**
     * The hand-off to the game's own refit screen.
     *
     * The button cannot start the mission itself: the title screen's state machine is obfuscated, and
     * reflecting into it would break on every game patch with a crash on the main menu -- the worst
     * possible place for one. So this stages the bench and says where to click. The return trip needs
     * no button at all, because [starterpack.TitleScreenHook] notices it.
     */
    private fun TooltipMakerAPI.buildBenchSection(inner: Float, template: Template) {
        buttons(inner, 26f, 12f, listOf(
            RowButton("Customize in Refit Screen", enabled = template.ships.isNotEmpty()) {
                BenchState.stage(template)
                SetupPanel.setStatus(
                    "Missions -> \"! StarterPack Refit Bench\" -> REFIT. Start the battle when you " +
                        "are done and your loadouts are saved back here."
                )
            },
        ))

        if (BenchState.awaitingReturn) {
            addPara(
                "Waiting on a refit trip. Open Missions from the main menu.",
                Misc.getHighlightColor(), 4f,
            )
        }
    }

    /**
     * One ship in the fleet list: its picture, its name on the button that selects it, and one line
     * saying what it is and how much of its ordnance is spent.
     */
    private fun TooltipMakerAPI.shipRow(inner: Float, ship: ShipEntry, selected: Boolean, onSelect: () -> Unit) {
        val hullSpec = Catalog.hullSpec(ship.hullId)
        val hullName = Catalog.nameOf(CatalogKind.HULL, ship.hullId)
        val gap = 6f
        val textW = inner - SHIP_ROW_H - gap

        val panel = Global.getSettings().createCustom(inner, SHIP_ROW_H, null)
        panel.spriteBox(0f, 0f, SHIP_ROW_H, SHIP_ROW_H, hullSpec?.spriteName.orEmpty(), framed = true)
        panel.tabButton(
            SHIP_ROW_H + gap, 0f, textW, 24f,
            ship.shipName.ifBlank { hullName }, selected, leftAlign = true, onPress = onSelect,
        )
        panel.CustomPanel(textW, 20f) {
            TooltipMakerPanel(textW, 20f) {
                if (hullSpec == null) {
                    addPara("Mod not enabled", DANGER, 2f)
                    return@TooltipMakerPanel
                }
                val used = formatOp(usedOrdnancePoints(ship, hullSpec.hullSize))
                val total = Catalog.baseOrdnancePoints(ship.hullId)
                val parts = ArrayList<String>()
                // The hull's name is already on the button unless the ship was given its own.
                if (ship.shipName.isNotBlank()) parts += hullName
                parts += Catalog.sizeLabel(hullSpec.hullSize)
                parts += "$used/$total OP"
                var line = parts.joinToString(", ")
                if (line.length > 30) line = parts.drop(1).joinToString(", ")
                if (ship.flagship) {
                    addPara("%s  $line", 2f, Misc.getGrayColor(), Misc.getHighlightColor(), "Flagship")
                } else {
                    addPara(line, Misc.getGrayColor(), 2f)
                }
            }
        }.anchorInTopLeftOfParent(SHIP_ROW_H + gap + 4f, 25f)
        addCustom(panel, 5f)
    }

    private fun move(template: Template, index: Int, delta: Int) {
        val target = index + delta
        if (index !in template.ships.indices || target !in template.ships.indices) return
        val ship = template.ships.removeAt(index)
        template.ships.add(target, ship)
        SetupPanel.selectedShip = target
    }

    // --- Right: the refit ------------------------------------------------------------------------

    private fun TooltipMakerAPI.buildEditor(inner: Float) {
        val template = SetupPanel.template ?: return
        val ship = template.ships.getOrNull(SetupPanel.selectedShip)
        if (ship == null) {
            addPara("Add a ship on the left to start building a loadout.", Misc.getGrayColor(), 8f)
            return
        }

        editingModule?.takeIf { it.first === ship }?.let { (_, slotId) ->
            if (buildModuleEditor(inner, ship, slotId)) return
        }
        editingModule = null

        val hullSpec = Catalog.hullSpec(ship.hullId)
        val hullSize = hullSpec?.hullSize

        // --- The ship at a glance: picture, what it is, what is spent ---
        val stockVariants = if (hullSpec == null) emptyList() else stockVariantsFor(ship.hullId)
        val cardGap = 12f
        val infoW = inner - CARD_H - cardGap
        val info = flowColumn(infoW) {
            pickerRow(
                "Hull", Catalog.nameOf(CatalogKind.HULL, ship.hullId), infoW,
                isEmpty = ship.hullId.isBlank(), labelWidth = 70f, pad = 0f,
            ) {
                SetupPanel.openPicker("Choose a hull", Catalog.entries(CatalogKind.HULL), ship.hullId, bigPictures = true) { entry ->
                    SetupPanel.edit {
                        if (entry.id != ship.hullId) {
                            // Slot ids and bay counts belong to the old hull, so a hull change has to
                            // clear the loadout. Keeping it would silently drop most of it at apply time
                            // and leave the rest in slots that mean something different now.
                            ship.hullId = entry.id
                            ship.weapons.clear()
                            ship.wings.clear()
                            ship.weaponGroups.clear()
                            ship.modules.clear()
                            ship.moduleLoadouts.clear()
                        }
                    }
                }
            }
            textRow("Name", ship.shipName, infoW, SetupPanel.bindings, labelWidth = 70f, pad = 4f) { text ->
                ship.shipName = text
                SetupPanel.markSaveNeeded()
            }
            val actions = ArrayList<RowButton>()
            actions += RowButton("Flagship", toggle = true, active = ship.flagship) {
                SetupPanel.edit { current ->
                    val wanted = !ship.flagship
                    // Exactly one flagship: setting this one clears the others rather than leaving a
                    // conflict for the applier to break the tie on.
                    current.ships.forEach { it.flagship = false }
                    ship.flagship = wanted
                }
            }
            if (hullSpec != null) {
                if (stockVariants.isNotEmpty()) {
                    actions += RowButton(
                        "Load a stock loadout (${stockVariants.size})",
                        tooltip = "Copies a ready-made loadout onto this ship. Change what you want after.",
                    ) {
                        SetupPanel.openPicker("Copy a stock loadout onto ${hullSpec.hullName}", stockVariants) { entry ->
                            SetupPanel.edit { copyFromVariant(ship, entry.id) }
                            SetupPanel.setStatus("Copied \"${entry.name}\" onto ${hullSpec.hullName}.")
                        }
                    }
                }
                actions += RowButton(
                    "Strip everything", color = DANGER,
                    tooltip = "Removes every weapon, fighter and hullmod, and all vents and capacitors.",
                ) {
                    SetupPanel.edit {
                        ship.weapons.clear()
                        ship.wings.clear()
                        ship.hullMods.clear()
                        ship.sMods.clear()
                        ship.permaMods.clear()
                        ship.dMods.clear()
                        ship.weaponGroups.clear()
                        ship.vents = 0
                        ship.capacitors = 0
                    }
                }
            }
            buttons(infoW, 24f, 5f, actions)
            if (hullSpec != null) {
                opBar(infoW, ship, ship.hullId, hullSize, 7f)
            } else if (ship.hullId.isNotBlank()) {
                addPara("The mod that adds this hull is not enabled. The ship is skipped until it is.", DANGER, 7f)
            }
        }
        val cardH = maxOf(CARD_H, info.position.height)
        val card = Global.getSettings().createCustom(inner, cardH, null)
        card.spriteBox(0f, 0f, CARD_H, CARD_H, hullSpec?.spriteName.orEmpty(), framed = true)
        card.addComponent(info).inTL(CARD_H + cardGap, 0f)
        addCustom(card, 0f)

        if (hullSpec == null) return

        buildModuleList(inner, ship)

        buildLoadout(inner, ship, ship.hullId, hullSize, attach = {}) { columnW ->
            modSection(
                columnW, "D-mods", DMOD_COLOR, ship.dMods, hullSize,
                hint = "Damage. Any D-mod also turns the hull into its (D) version.",
                addLabel = "+ Add a D-mod",
                pickerTitle = "Add a D-mod",
                entries = { Catalog.entries(CatalogKind.DMOD) },
                showCost = false,
                attach = {},
            )
        }
    }

    /** Side of the ship picture at the top of the editor. */
    private const val CARD_H = 112f

    private val DMOD_COLOR = Color(255, 150, 60)

    // --- Modules ---------------------------------------------------------------------------------

    /**
     * The module the editor is showing instead of the ship, as (ship, slot id), or null for the ship.
     *
     * Held against the ship object rather than its index, so selecting another ship by any route --
     * the list, a removal, a template switch -- lands back on that ship's own editor without every
     * route having to reset this.
     */
    private var editingModule: Pair<ShipEntry, String>? = null

    /**
     * The ship's modules, one button each, which open that module in the editor.
     *
     * Which module goes in a slot is fixed by the hull's design -- the refit screen will not swap one
     * either -- so a module is opened to change what is fitted on it, the way the refit screen's
     * module tabs work.
     */
    private fun TooltipMakerAPI.buildModuleList(inner: Float, ship: ShipEntry) {
        val moduleSlots = Catalog.moduleSlotIds(ship.hullId)
        if (moduleSlots.isEmpty()) return

        addSectionHeading("Modules (${moduleSlots.size})", Alignment.MID, 12f)
        addPara(
            "Parts of this ship. Open one to change what is fitted on it.",
            Misc.getGrayColor(), 2f,
        )
        val defaults = Catalog.defaultModules(ship.hullId)
        for ((index, slotId) in moduleSlots.withIndex()) {
            val moduleId = Catalog.resolveModule(ship.modules[slotId], defaults[slotId])
            if (moduleId == null) {
                addPara("Module ${index + 1}: nothing in your mod list fits this slot.", DANGER, 2f)
                continue
            }
            val refitted = storedModuleLoadout(ship, slotId, moduleId) != null
            val state = if (refitted) "refitted" else "standard loadout"
            buttons(inner, 24f, 4f, listOf(
                RowButton("Module ${index + 1}: ${Catalog.moduleName(moduleId)} ($state)") {
                    editingModule = ship to slotId
                    SetupPanel.markDirty()
                },
            ))
        }
    }

    /**
     * One module's refit: the same loadout sections as a ship, minus what a module cannot have.
     *
     * A module nobody has refitted is shown from its stock variant and only stored in the template
     * on the first change, so looking at one changes nothing and an untouched module keeps following
     * the mod that adds it. Returns false, drawing nothing, when the slot no longer resolves.
     */
    private fun TooltipMakerAPI.buildModuleEditor(inner: Float, ship: ShipEntry, slotId: String): Boolean {
        val slots = Catalog.moduleSlotIds(ship.hullId)
        val index = slots.indexOf(slotId)
        if (index < 0) return false
        val moduleId = Catalog.resolveModule(ship.modules[slotId], Catalog.defaultModules(ship.hullId)[slotId])
            ?: return false
        val stock = Catalog.variant(moduleId) ?: return false
        val moduleHullId = Catalog.moduleHullId(moduleId) ?: return false
        val moduleSize = Catalog.hullSpec(moduleHullId)?.hullSize

        val stored = storedModuleLoadout(ship, slotId, moduleId)
        val part = stored ?: BenchImport.moduleLoadoutOf(stock).also { it.hullId = moduleHullId }
        // Replaces rather than fills in: a loadout left over from another hull in this slot, after a
        // mod update, is not the one being shown and must not survive the edit.
        val attach = { if (ship.moduleLoadouts[slotId] !== part) ship.moduleLoadouts[slotId] = part }

        val shipLabel = ship.shipName.ifBlank { Catalog.nameOf(CatalogKind.HULL, ship.hullId) }
        addSectionHeading("Module ${index + 1}: ${Catalog.moduleName(moduleId)}", Alignment.MID, 0f)
        addPara(
            if (stored != null) "Part of %s. Refitted: this loadout is built instead of the standard one."
            else "Part of %s. Standard loadout: it is stored only once you change something.",
            2f, Misc.getHighlightColor(), shipLabel,
        )
        buttons(inner, 24f, 8f, listOf(
            RowButton("Back to the ship") {
                editingModule = null
                SetupPanel.markDirty()
            },
            RowButton("Reset to standard", color = DANGER, enabled = stored != null) {
                SetupPanel.edit { ship.moduleLoadouts.remove(slotId) }
            },
            RowButton("Strip everything", color = DANGER) {
                SetupPanel.edit {
                    attach()
                    part.weapons.clear()
                    part.wings.clear()
                    part.hullMods.clear()
                    part.sMods.clear()
                    part.permaMods.clear()
                    part.weaponGroups.clear()
                    part.vents = 0
                    part.capacitors = 0
                }
            },
        ))

        opBar(inner, part, moduleHullId, moduleSize, 8f)
        buildLoadout(inner, part, moduleHullId, moduleSize, attach)
        return true
    }

    /** The module's stored refit, if it has one for the module that is actually in the slot. */
    private fun storedModuleLoadout(ship: ShipEntry, slotId: String, moduleId: String): ShipEntry? =
        ship.moduleLoadouts[slotId]?.takeIf { it.hullId == Catalog.moduleHullId(moduleId) }

    // --- Loadout ---------------------------------------------------------------------------------

    /** The ordnance budget as a bar. Red, and saying so, once the loadout is over it. */
    private fun TooltipMakerAPI.opBar(
        width: Float, part: ShipEntry, hullId: String, hullSize: ShipAPI.HullSize?, pad: Float,
    ) {
        val total = Catalog.baseOrdnancePoints(hullId)
        val used = usedOrdnancePoints(part, hullSize)
        val text = "Ordnance points: ${formatOp(used)} / $total" +
            if (used > total) "  -  over the limit" else ""
        meterBar(width, used, total.toFloat(), text, pad)
    }

    /**
     * Everything a refit can change on [part]: flux, then weapons and fighters on the left and the
     * hullmod lists on the right.
     *
     * Shared by ships and modules. [hullId] is the hull the slots belong to, and [attach] runs before
     * every change -- it is how a module shown from its stock loadout joins the template the moment
     * it is first edited. [extraMods] adds lists under the hullmod ones (a ship's D-mods).
     */
    private fun TooltipMakerAPI.buildLoadout(
        inner: Float,
        part: ShipEntry,
        hullId: String,
        hullSize: ShipAPI.HullSize?,
        attach: () -> Unit,
        extraMods: TooltipMakerAPI.(columnW: Float) -> Unit = {},
    ) {
        // --- Flux ---
        // The refit screen's own cap, which is per hull size rather than per hull. The headroom
        // above the quoted base is the Flux Regulation allowance -- a template is written long
        // before we know which skills the character will have, so a skilled build stays reachable.
        val fluxCap = Catalog.maxFluxUpgrades(hullSize)
        val baseFluxCap = Catalog.baseFluxUpgradeCap(hullSize)
        val fluxW = 290f
        val flux = ArrayList<CustomPanelAPI>()
        flux += intRowPanel("Vents", part.vents, fluxW, SetupPanel.bindings, max = fluxCap, labelWidth = 90f,
            onStepped = { SetupPanel.markDirty() }) { value ->
            attach()
            part.vents = value
            SetupPanel.markSaveNeeded()
        }
        flux += intRowPanel("Capacitors", part.capacitors, fluxW, SetupPanel.bindings, max = fluxCap,
            labelWidth = 90f,
            onStepped = { SetupPanel.markDirty() }) { value ->
            attach()
            part.capacitors = value
            SetupPanel.markSaveNeeded()
        }
        val noteW = inner - fluxW * 2 - COLUMN_GAP * 2
        if (noteW >= 240f) {
            flux += notePanel(noteW, 22f, "Limit $baseFluxCap each, $fluxCap with Flux Regulation.")
        }
        columns(8f, COLUMN_GAP, flux)

        val twoColumns = inner >= TWO_COLUMN_MIN_W
        val columnW = if (twoColumns) (inner - COLUMN_GAP) / 2f else inner

        // --- Left: weapons and fighters ---
        val left = flowColumn(columnW) {
            val slots = Catalog.fittableSlots(hullId)
            addSectionHeading(
                "Weapons (${slots.count { part.weapons.containsKey(it.id) }}/${slots.size})",
                Alignment.MID, 0f,
            )
            if (slots.isEmpty()) {
                addPara("No weapon slots.", Misc.getGrayColor(), 4f)
            }
            val slotLabels = slotLabels(slots)
            for (slot in slots) {
                val fitted = part.weapons[slot.id]
                val entry = fitted?.let { Catalog.lookup(CatalogKind.WEAPON, it) }
                val label = slotLabels[slot.id] ?: slot.id
                addCustom(pickerRowPanel(
                    label,
                    entry?.name ?: fitted ?: "Empty",
                    columnW,
                    isEmpty = fitted == null,
                    labelWidth = SLOT_LABEL_W,
                    height = ROW_H,
                    accent = mountColor(slot.safeGet { weaponType }),
                    icon = entry?.sprite.orEmpty(),
                    note = entry?.takeIf { it.opCost > 0f }?.let { "${formatOp(it.opCost)} OP" }.orEmpty(),
                    details = entry,
                    onClear = { SetupPanel.edit { attach(); part.weapons.remove(slot.id) } },
                ) {
                    // Filtered by the engine's own weaponFits, so the list holds only what will actually
                    // mount here -- forty candidates instead of eighteen hundred.
                    SetupPanel.openPicker(
                        "Choose a weapon for $label",
                        Catalog.weaponsFitting(slot),
                        fitted,
                    ) { picked ->
                        SetupPanel.edit { attach(); part.weapons[slot.id] = picked.id }
                    }
                }, 3f)
            }

            val bays = Catalog.fittableBayCount(hullId)
            if (bays > 0) {
                addSectionHeading(
                    "Fighter bays (${(0 until bays).count { part.wings.getOrNull(it) != null }}/$bays)",
                    Alignment.MID, 12f,
                )
                for (bay in 0 until bays) {
                    val fitted = part.wings.getOrNull(bay)
                    val entry = fitted?.let { Catalog.lookup(CatalogKind.FIGHTER, it) }
                    addCustom(pickerRowPanel(
                        "Bay ${bay + 1}",
                        entry?.name ?: fitted ?: "Empty",
                        columnW,
                        isEmpty = fitted == null,
                        labelWidth = SLOT_LABEL_W,
                        height = ROW_H,
                        icon = entry?.sprite.orEmpty(),
                        note = entry?.takeIf { it.opCost > 0f }?.let { "${formatOp(it.opCost)} OP" }.orEmpty(),
                        details = entry,
                        onClear = { SetupPanel.edit { attach(); setWing(part, bay, null) } },
                    ) {
                        SetupPanel.openPicker(
                            "Choose a fighter wing for bay ${bay + 1}",
                            Catalog.entries(CatalogKind.FIGHTER),
                            fitted,
                        ) { picked ->
                            SetupPanel.edit { attach(); setWing(part, bay, picked.id) }
                        }
                    }, 3f)
                }
            }
        }

        // --- Right: the hullmod lists ---
        val right = flowColumn(columnW) {
            modSection(
                columnW, "Hullmods", Misc.getBasePlayerColor(), part.hullMods, hullSize,
                hint = "Normal hullmods. They cost ordnance points.",
                addLabel = "+ Add a hullmod",
                pickerTitle = "Add a hullmod",
                entries = { Catalog.entries(CatalogKind.HULLMOD) },
                showCost = true,
                attach = attach,
                first = true,
            )
            modSection(
                columnW, "S-mods", Misc.getStoryOptionColor(), part.sMods, hullSize,
                hint = "Built into the ship for free, the way a story point does it. They count " +
                    "toward the ship's S-mod limit.",
                addLabel = "+ Add an S-mod",
                pickerTitle = "Add an S-mod",
                entries = { Catalog.entries(CatalogKind.HULLMOD).filter { canBuildIn(it.id) } },
                showCost = false,
                attach = attach,
            )
            modSection(
                columnW, "Free built-ins, not counted as S-mods", Misc.getBasePlayerColor(),
                part.permaMods, hullSize,
                hint = "Built into the ship for free. They do not count toward the S-mod limit. " +
                    "A normal game has no way to do this.",
                addLabel = "+ Add a free built-in",
                pickerTitle = "Add a free built-in hullmod",
                entries = { Catalog.entries(CatalogKind.HULLMOD).filter { canBuildIn(it.id) } },
                showCost = false,
                attach = attach,
            )
            extraMods(columnW)
        }

        if (twoColumns) {
            columns(12f, COLUMN_GAP, listOf(left, right))
        } else {
            addCustom(left, 12f)
            addCustom(right, 12f)
        }
        addSpacer(16f)
    }

    /**
     * Puts a wing in a bay. The model's wing list is positional, so it is padded out to the bay
     * first -- here, at the moment of an edit, so that drawing the editor never changes the model.
     */
    private fun setWing(part: ShipEntry, bay: Int, wingId: String?) {
        while (part.wings.size <= bay) part.wings.add(null)
        part.wings[bay] = wingId
    }

    // --- Sections --------------------------------------------------------------------------------

    /**
     * One list of hullmods: a coloured heading, a row per mod with its icon, cost and a remove
     * cross, then an add button whose hover text says what the list is for.
     *
     * The four lists differ only in where they are stored and what the applier does with them, so
     * they share this rather than being copy-pasted four times with subtly different behaviour.
     */
    private fun TooltipMakerAPI.modSection(
        width: Float,
        heading: String,
        color: Color,
        mods: MutableList<String>,
        hullSize: ShipAPI.HullSize?,
        hint: String,
        addLabel: String,
        pickerTitle: String,
        entries: () -> List<CatalogEntry>,
        showCost: Boolean,
        attach: () -> Unit,
        first: Boolean = false,
    ) {
        addSectionHeading("$heading (${mods.size})", color, dim(color, 0.3f), Alignment.MID, if (first) 0f else 12f)

        for (modId in ArrayList(mods)) {
            val entry = Catalog.lookup(CatalogKind.HULLMOD, modId) ?: Catalog.lookup(CatalogKind.DMOD, modId)
            val cost = if (showCost) Catalog.hullModCost(modId, hullSize) else 0
            addCustom(pickerRowPanel(
                "", entry?.name ?: modId, width,
                labelWidth = 0f,
                height = ROW_H,
                icon = entry?.sprite.orEmpty(),
                note = if (showCost) (if (cost > 0) "$cost OP" else "") else null,
                details = entry,
                onClear = { SetupPanel.edit { attach(); mods.remove(modId) } },
            ) {
                // Clicking the mod itself swaps it for another, which is what you want far more often
                // than removing and re-adding.
                SetupPanel.openPicker(pickerTitle, entries(), modId) { picked ->
                    SetupPanel.edit {
                        attach()
                        val index = mods.indexOf(modId)
                        if (index >= 0 && picked.id !in mods) mods[index] = picked.id
                    }
                }
            }, 3f)
        }

        buttons(width, 22f, 3f, listOf(
            RowButton(addLabel, tooltip = hint) {
                SetupPanel.openPicker(pickerTitle, entries()) { picked ->
                    SetupPanel.edit { attach(); if (picked.id !in mods) mods += picked.id }
                }
            },
        ))
    }

    // --- Helpers ---------------------------------------------------------------------------------

    private fun canBuildIn(modId: String): Boolean =
        Catalog.hullModSpec(modId)?.let { Catalog.canBuildIn(it) } ?: false

    /**
     * Human names for a hull's weapon slots, keyed by slot id.
     *
     * The raw slot id (`WS0001`) means nothing to anyone building a loadout -- it is an internal
     * handle, and the refit screen never shows it. What actually distinguishes two slots to a player
     * is size, mount type and *which one of the several identical ones* it is, so that is what this
     * produces: "Medium Ballistic turret 2".
     *
     * The number is only added when a hull has more than one slot of that exact kind; a ship with a
     * single large hardpoint gets "Large Ballistic hardpoint", not "... 1".
     */
    private fun slotLabels(slots: List<WeaponSlotAPI>): Map<String, String> {
        fun kindOf(slot: WeaponSlotAPI): String {
            val size = slot.safeGet { slotSize?.displayName }.orEmpty()
            val type = slot.safeGet { weaponType?.displayName }.orEmpty()
                .lowercase().replaceFirstChar { it.uppercase() }
            val mount = when {
                slot.safeBool { isHardpoint } -> "hardpoint"
                slot.safeBool { isTurret } -> "turret"
                else -> ""
            }
            return listOf(size, type, mount).filter { it.isNotBlank() }.joinToString(" ")
        }

        val totals = HashMap<String, Int>()
        for (slot in slots) totals[kindOf(slot)] = (totals[kindOf(slot)] ?: 0) + 1

        val seen = HashMap<String, Int>()
        val out = LinkedHashMap<String, String>()
        for (slot in slots) {
            val kind = kindOf(slot)
            val index = (seen[kind] ?: 0) + 1
            seen[kind] = index
            val name = kind.ifBlank { slot.id }
            out[slot.id] = if ((totals[kind] ?: 0) > 1) "$name $index" else name
        }
        return out
    }

    /**
     * What the loadout costs.
     *
     * Computed from specs rather than by building a real variant: the editor runs at the main menu
     * where there is no character, and `computeOPCost` wants character stats. Skill bonuses are
     * therefore not included, which makes this the *base* cost -- pessimistic, and pessimistic is the
     * right direction for a budget display.
     */
    private fun usedOrdnancePoints(ship: ShipEntry, hullSize: ShipAPI.HullSize?): Float {
        var used = (ship.vents + ship.capacitors).toFloat()
        for (weaponId in ship.weapons.values) {
            used += Catalog.lookup(CatalogKind.WEAPON, weaponId)?.opCost ?: 0f
        }
        for (wingId in ship.wings.filterNotNull()) {
            used += Catalog.lookup(CatalogKind.FIGHTER, wingId)?.opCost ?: 0f
        }
        // Only regular hullmods cost OP. S-mods, free built-ins and D-mods are all free by
        // construction, which is most of why you would use them here.
        for (modId in ship.hullMods) {
            used += Catalog.hullModCost(modId, hullSize).toFloat()
        }
        return used
    }

    /**
     * Every stock variant defined for a hull, as picker entries.
     *
     * Built on demand rather than cached in [Catalog] because it is per-hull and only ever consulted
     * when you press the button.
     */
    private fun stockVariantsFor(hullId: String): List<CatalogEntry> {
        if (hullId.isBlank()) return emptyList()
        val ids = runCatching {
            Global.getSettings().hullIdToVariantListMap?.getList(hullId).orEmpty()
        }.getOrDefault(emptyList())

        return ids.mapNotNull { variantId ->
            val variant = runCatching { Global.getSettings().getVariant(variantId) }.getOrNull()
                ?: return@mapNotNull null
            CatalogEntry(
                id = variantId,
                name = variant.displayName.orEmpty().ifBlank { variantId },
                primary = "${variant.fittedWeaponSlots?.size ?: 0} weapons",
                secondary = "${variant.numFluxVents}v / ${variant.numFluxCapacitors}c",
                sourceMod = variantId,
                sprite = variant.hullSpec?.spriteName.orEmpty(),
            )
        }.sortedBy { it.name.lowercase() }
    }

    /**
     * Copies a stock variant's loadout into the template entry.
     *
     * Only non-built-in content is copied: built-in weapons, wings and hullmods come from the hull
     * itself and are re-applied automatically when the variant is rebuilt, so copying them would
     * either duplicate them or fail to install into slots that are not ours to fill.
     */
    private fun copyFromVariant(ship: ShipEntry, variantId: String) {
        val variant: ShipVariantAPI = runCatching { Global.getSettings().getVariant(variantId) }
            .getOrNull() ?: return

        ship.weapons.clear()
        ship.wings.clear()
        ship.hullMods.clear()
        ship.sMods.clear()
        ship.permaMods.clear()
        ship.weaponGroups.clear()
        ship.modules.clear()
        ship.moduleLoadouts.clear()

        // Modules are part of what a stock variant *is* -- two variants of one modular hull can carry
        // different ones -- so they come across with the loadout rather than being left to the
        // applier's default. Each arrives with its own stock loadout, so any refit of the old ones goes.
        val moduleSlots = Catalog.moduleSlotIds(ship.hullId)
        if (moduleSlots.isNotEmpty()) {
            ship.modules.putAll(
                Catalog.modulesOf(variant).filter { (slot, id) -> slot in moduleSlots && Catalog.isStableModuleId(id) }
            )
        }

        for (slotId in Catalog.fittableSlots(ship.hullId).map { it.id }) {
            runCatching { variant.getWeaponId(slotId) }.getOrNull()?.let { ship.weapons[slotId] = it }
        }

        val hullSpec = Catalog.hullSpec(ship.hullId)
        if (hullSpec != null) {
            val fittableBays = (0 until hullSpec.fighterBays)
                .filter { runCatching { !hullSpec.isBuiltInWing(it) }.getOrDefault(true) }
            for (bayIndex in fittableBays) {
                ship.wings += runCatching { variant.getWingId(bayIndex) }.getOrNull()?.ifBlank { null }
            }
        }

        val sMods = runCatching { variant.sMods.orEmpty().toSet() }.getOrDefault(emptySet())
        val permaMods = runCatching { variant.permaMods.orEmpty().toSet() }.getOrDefault(emptySet())
        for (modId in runCatching { variant.nonBuiltInHullmods.orEmpty() }.getOrDefault(emptyList())) {
            when {
                modId in sMods -> ship.sMods += modId
                modId in permaMods -> ship.permaMods += modId
                else -> ship.hullMods += modId
            }
        }

        ship.vents = runCatching { variant.numFluxVents }.getOrDefault(0)
        ship.capacitors = runCatching { variant.numFluxCapacitors }.getOrDefault(0)
    }
}
