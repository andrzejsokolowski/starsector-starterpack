package starterpack.apply

import com.fs.starfarer.api.Global
import com.fs.starfarer.api.campaign.CampaignFleetAPI
import com.fs.starfarer.api.campaign.CargoAPI
import com.fs.starfarer.api.campaign.PersistentUIDataAPI.AbilitySlotsAPI
import com.fs.starfarer.api.campaign.SpecialItemData
import com.fs.starfarer.api.combat.ShipHullSpecAPI
import com.fs.starfarer.api.combat.ShipVariantAPI
import com.fs.starfarer.api.fleet.FleetMemberAPI
import com.fs.starfarer.api.fleet.FleetMemberType
import com.fs.starfarer.api.impl.campaign.DModManager
import com.fs.starfarer.api.impl.campaign.ids.Factions
import com.fs.starfarer.api.loading.VariantSource
import com.fs.starfarer.api.loading.WeaponGroupSpec
import com.fs.starfarer.api.loading.WeaponGroupType
import starterpack.catalog.Catalog
import starterpack.model.CargoSpec
import starterpack.model.Hotbar
import starterpack.model.ShipEntry
import starterpack.model.Template
import starterpack.model.WeaponGroup

/**
 * What an apply actually did, so the console and the auto-apply log can say something specific.
 *
 * Warnings are collected rather than thrown. A template naming one weapon from a mod you turned off
 * should still give you the other eleven ships -- reporting the gap is far more useful than refusing
 * the whole operation, and the ids are printed so you can see exactly what went missing.
 */
class ApplyResult(
    val shipsAdded: Int = 0,
    val mothballedAdded: Int = 0,
    val cargoStacks: Int = 0,
    val abilitiesGranted: Int = 0,
    val hotbarSlots: Int = 0,
    val reputationsSet: Int = 0,
    val warnings: List<String> = emptyList(),
    val failure: String? = null,
) {
    val succeeded: Boolean get() = failure == null

    fun describe(): String {
        failure?.let { return it }
        val parts = ArrayList<String>(5)
        if (shipsAdded > 0) parts += "$shipsAdded ship${if (shipsAdded == 1) "" else "s"}"
        if (mothballedAdded > 0) parts += "$mothballedAdded mothballed"
        if (cargoStacks > 0) parts += "$cargoStacks cargo stacks"
        if (abilitiesGranted > 0) parts += "$abilitiesGranted abilities"
        if (hotbarSlots > 0) parts += "$hotbarSlots hotbar slots"
        if (reputationsSet > 0) parts += "$reputationsSet faction standing${if (reputationsSet == 1) "" else "s"}"
        return if (parts.isEmpty()) "nothing to apply" else parts.joinToString(", ")
    }
}

/**
 * Stamps a [Template] onto the running campaign.
 *
 * ## Once per campaign
 *
 * A flag in the sector's persistent data records that a pack was applied. Applying twice would
 * double the credits and re-add every ship, which in a mod whose entire job is "start from a known
 * state" is never what you meant. [apply] refuses on an already-stamped save unless `force` is set,
 * and the flag lives in the save rather than in the template store so that two campaigns from the
 * same template are independent.
 *
 * ## Ids are validated, never assumed
 *
 * Every id is resolved through [Catalog] and a miss becomes a warning, not an exception. Templates
 * are shared between mod lists and hand-edited; treating an unknown id as fatal would make the
 * feature fragile in exactly the situation it exists for.
 *
 * ## Order matters
 *
 * The fleet is built before cargo so that mothballed hulls land in a hold that has already been
 * cleared, and abilities are granted before hotbar slots are written because the engine drops a slot
 * assignment for an ability the character does not know.
 */
object TemplateApplier {

    /** Key in `sector.getPersistentData()`. Presence, not value, is what marks the save. */
    private const val APPLIED_KEY = "\$starterpack_applied"

    private val log = Global.getLogger(TemplateApplier::class.java)

    /** Makes every generated variant id distinct within a process. See [buildVariant]. */
    private var variantCounter = 0

    fun hasBeenApplied(): Boolean =
        Global.getSector()?.persistentData?.containsKey(APPLIED_KEY) == true

    /** Which template stamped this save, or null if none has. */
    fun appliedTemplateName(): String? =
        Global.getSector()?.persistentData?.get(APPLIED_KEY) as? String

    /**
     * [onShipBuilt] is told about every ship that made it into the fleet, with its index in
     * [Template.ships], so a snapshot can put its officers back on the right hulls.
     */
    @JvmOverloads
    fun apply(
        template: Template,
        force: Boolean = false,
        onShipBuilt: ((index: Int, member: FleetMemberAPI) -> Unit)? = null,
    ): ApplyResult {
        val sector = Global.getSector()
            ?: return ApplyResult(failure = "No campaign is running.")
        if (hasBeenApplied() && !force) {
            val previous = appliedTemplateName() ?: "a template"
            return ApplyResult(
                failure = "This campaign already had \"$previous\" applied. Add 'force' to apply anyway."
            )
        }

        val fleet = sector.playerFleet
            ?: return ApplyResult(failure = "No player fleet to apply to.")

        val warnings = ArrayList<String>()
        var shipsAdded = 0
        var mothballedAdded = 0

        // --- Fleet ---------------------------------------------------------------------------
        // Never disband into nothing. A fleet with no ships is a campaign you cannot play, and a
        // template that only sets credits should not be able to produce one by leaving replaceFleet
        // at its default.
        if (template.replaceFleet && template.ships.isNotEmpty()) clearFleet(fleet)

        var flagshipAssigned = false
        for ((index, entry) in template.ships.withIndex()) {
            val member = buildMember(entry, warnings) ?: continue
            fleet.fleetData.addFleetMember(member)
            shipsAdded++
            onShipBuilt?.let { callback -> runCatching { callback(index, member) } }
            // Only the first flagged entry wins; a template with two flagships is a hand-edit slip,
            // and silently promoting the last one would be surprising.
            if (entry.flagship && !flagshipAssigned) {
                fleet.fleetData.setFlagship(member)
                flagshipAssigned = true
            }
        }
        // A fleet with no flagship is a broken campaign -- the game expects a ship you are flying.
        if (!flagshipAssigned) {
            fleet.fleetData.membersListCopy.firstOrNull()?.let { fleet.fleetData.setFlagship(it) }
        }

        // --- Cargo ---------------------------------------------------------------------------
        val cargo = fleet.cargo
        if (template.replaceCargo && cargo != null) clearCargo(cargo)

        var cargoStacks = 0
        if (cargo != null) {
            cargoStacks = applyCargo(cargo, template.cargo, warnings)
            for (entry in template.mothballed) {
                val member = buildMember(entry, warnings) ?: continue
                if (addMothballed(cargo, member)) mothballedAdded++
            }
        }

        // --- Character -----------------------------------------------------------------------
        template.credits?.let { cargo?.credits?.set(it.toFloat()) }

        val stats = sector.playerPerson?.stats
        if (stats != null) {
            // Level first: the engine grants points of its own when the level goes up, and our
            // explicit grant should sit on top of that rather than be swallowed by it.
            template.level?.let { level -> runCatching { stats.level = level } }
            if (template.skillPoints > 0) runCatching { stats.addPoints(template.skillPoints) }
            if (template.storyPoints > 0) runCatching { stats.addStoryPoints(template.storyPoints) }
        } else {
            warnings += "No player character; skill points, story points and level were skipped."
        }

        // --- Reputation ----------------------------------------------------------------------
        val standings = LinkedHashMap<String, Float>()
        val reputationsSet = applyReputations(template, warnings, standings)

        // --- Abilities and hotbar ------------------------------------------------------------
        val abilitiesGranted = grantAbilities(template.hotbar, warnings)
        val hotbarSlots = applyHotbar(template.hotbar, warnings)
        applyStartStates(template.hotbar, fleet, warnings)

        // Both are set above for whatever looks at them straight away, and held through the first
        // moments of play, where a commission and the game start itself would otherwise undo them.
        StartEnforcer.schedule(standings, template.hotbar.startOn)

        runCatching { fleet.forceSync() }
        sector.persistentData[APPLIED_KEY] = template.name

        val result = ApplyResult(
            shipsAdded = shipsAdded,
            mothballedAdded = mothballedAdded,
            cargoStacks = cargoStacks,
            abilitiesGranted = abilitiesGranted,
            hotbarSlots = hotbarSlots,
            reputationsSet = reputationsSet,
            warnings = warnings,
        )
        log.info("StarterPack: applied \"${template.name}\" -- ${result.describe()}")
        warnings.forEach { log.warn("StarterPack: $it") }
        return result
    }

    // --- Reputation ----------------------------------------------------------------------------

    /**
     * Sets the player's standing with each faction the template names, and returns how many were set.
     *
     * "All factions" covers the ones the intel screen lists, then the per-faction values are laid on
     * top, so `all -50, independent 0` reads the way it is written. The standing is set on the player
     * faction, which is what the console's `setrelation` does: the game keeps one number per pair and
     * either side can write it.
     */
    private fun applyReputations(
        template: Template,
        warnings: MutableList<String>,
        applied: MutableMap<String, Float>,
    ): Int {
        if (template.allReputation == null && template.reputations.isEmpty()) return 0
        val sector = Global.getSector() ?: return 0
        val player = sector.playerFaction
        if (player == null) {
            warnings += "No player faction; faction standings were skipped."
            return 0
        }

        val targets = LinkedHashMap<String, Int>()
        template.allReputation?.let { value ->
            for (faction in sector.allFactions.orEmpty()) {
                if (faction == null || faction.id == Factions.PLAYER) continue
                if (!runCatching { faction.isShowInIntelTab }.getOrDefault(false)) continue
                targets[faction.id] = value
            }
        }
        for ((factionId, value) in template.reputations) {
            if (factionId == Factions.PLAYER) continue
            if (sector.getFaction(factionId) == null) {
                warnings += "Unknown faction '$factionId' -- its standing was left as the game set it."
                continue
            }
            targets[factionId] = value
        }

        var set = 0
        for ((factionId, value) in targets) {
            val standing = Template.clampReputation(value) / 100f
            runCatching { player.setRelationship(factionId, standing) }
                .onSuccess { set++; applied[factionId] = standing }
                .onFailure { warnings += "Could not set the standing with '$factionId': ${it.message}" }
        }
        return set
    }

    // --- Fleet ---------------------------------------------------------------------------------

    private fun clearFleet(fleet: CampaignFleetAPI) {
        // Copy first: removing while iterating the live list is how you drop every other ship.
        for (member in fleet.fleetData.membersListCopy) {
            runCatching { fleet.fleetData.removeFleetMember(member) }
        }
    }

    /** Internal so the refit bench can stand the same ships up inside a mission. */
    internal fun buildMember(entry: ShipEntry, warnings: MutableList<String>): FleetMemberAPI? {
        val variant = buildVariant(entry, warnings) ?: return null
        val member = runCatching {
            Global.getFactory().createFleetMember(FleetMemberType.SHIP, variant)
        }.getOrElse {
            warnings += "Could not create a fleet member for hull '${entry.hullId}': ${it.message}"
            return null
        }
        if (entry.shipName.isNotBlank()) runCatching { member.shipName = entry.shipName }
        entry.combatReadiness?.let { cr -> runCatching { member.repairTracker.cr = cr.coerceIn(0f, 1f) } }
        return member
    }

    /**
     * Turns one [ShipEntry] into a live variant.
     *
     * The D-hull swap happens before anything else is installed, because it replaces the hull spec
     * outright -- doing it afterwards would discard the weapons and mods already fitted. That is the
     * same order vanilla uses when a recovered wreck gets its damage.
     */
    private fun buildVariant(entry: ShipEntry, warnings: MutableList<String>): ShipVariantAPI? {
        val hullSpec = Catalog.hullSpec(entry.hullId)
        if (hullSpec == null) {
            warnings += "Unknown hull '${entry.hullId}' -- ship skipped."
            return null
        }

        // Unique per built ship: two Onslaughts in one template would otherwise share a variant id,
        // and an id is the handle the game uses to tell one refit variant from another.
        val variantId = "${entry.hullId}_starterpack_${variantCounter++}"
        val variant = runCatching {
            Global.getSettings().createEmptyVariant(variantId, hullSpec)
        }.getOrElse {
            warnings += "Could not create a variant for hull '${entry.hullId}': ${it.message}"
            return null
        }
        variant.source = VariantSource.REFIT

        val validDMods = entry.dMods.filter { id ->
            (Catalog.hullModSpec(id) != null).also {
                if (!it) warnings += "Unknown D-mod '$id' on '${entry.hullId}' -- skipped."
            }
        }
        if (validDMods.isNotEmpty()) runCatching { DModManager.setDHull(variant) }

        // --- Modules ---
        // After the D-hull swap, which replaces the hull spec outright, and before anything is
        // fitted: the modules are part of what the ship *is*, not part of its loadout.
        installModules(variant, entry, warnings)

        fitLoadout(variant, entry, hullSpec, "'${entry.hullId}'", warnings)

        for (modId in validDMods) {
            runCatching {
                // Mirrors DModManager: un-suppress first, in case the D-hull we just swapped to
                // already carries this mod in a suppressed state.
                variant.removeSuppressedMod(modId)
                variant.addPermaMod(modId, false)
            }
        }

        return variant
    }

    /**
     * Fits everything a refit can change: weapons, fighters, hullmods, flux and weapon groups.
     *
     * Shared by ships and their modules, which differ only in what happens around it -- a ship also
     * gets its D-hull swap, its modules and its D-mods. [label] names the ship or module in warnings.
     */
    private fun fitLoadout(
        variant: ShipVariantAPI,
        entry: ShipEntry,
        hullSpec: ShipHullSpecAPI,
        label: String,
        warnings: MutableList<String>,
    ) {
        // --- Weapons ---
        for ((slotId, weaponId) in entry.weapons) {
            if (Catalog.weaponSpec(weaponId) == null) {
                warnings += "Unknown weapon '$weaponId' on $label -- slot $slotId left empty."
                continue
            }
            runCatching { variant.addWeapon(slotId, weaponId) }.onFailure {
                warnings += "Could not fit '$weaponId' into slot $slotId on $label."
            }
        }

        // --- Fighters ---
        // An empty variant has no wing list until the hull's built-ins are installed, and
        // setWingId writes by index into that list. Doing this first is what makes bay assignment
        // land rather than fall out of range.
        runCatching { variant.refreshBuiltInWings() }

        // Template bay N means "the Nth bay the player can actually fill". Built-in wings own their
        // bay permanently, so the indices the engine wants are the non-built-in ones, in order.
        val fittableBayIndices = (0 until (hullSpec.fighterBays))
            .filter { index -> runCatching { !hullSpec.isBuiltInWing(index) }.getOrDefault(true) }
        for ((position, wingId) in entry.wings.withIndex()) {
            if (wingId == null) continue
            val bayIndex = fittableBayIndices.getOrNull(position)
            if (bayIndex == null) {
                warnings += "$label has no bay ${position + 1} -- wing '$wingId' skipped."
                continue
            }
            if (Catalog.wingSpec(wingId) == null) {
                warnings += "Unknown fighter wing '$wingId' on $label -- bay left empty."
                continue
            }
            runCatching { variant.setWingId(bayIndex, wingId) }.onFailure {
                warnings += "Could not fit wing '$wingId' into bay ${position + 1} on $label."
            }
        }

        // --- Hullmods ---
        for (modId in entry.hullMods) {
            if (Catalog.hullModSpec(modId) == null) {
                warnings += "Unknown hullmod '$modId' on $label -- skipped."
                continue
            }
            runCatching { variant.addMod(modId) }
        }
        // S-mods and free built-ins differ only in the isSMod flag: both are permanent and cost no
        // OP, but only an S-mod counts against the ship's built-in limit and shows the S-mod bonus.
        for (modId in entry.sMods) {
            if (Catalog.hullModSpec(modId) == null) {
                warnings += "Unknown S-mod '$modId' on $label -- skipped."
                continue
            }
            runCatching { variant.addPermaMod(modId, true) }
        }
        for (modId in entry.permaMods) {
            if (Catalog.hullModSpec(modId) == null) {
                warnings += "Unknown built-in hullmod '$modId' on $label -- skipped."
                continue
            }
            runCatching { variant.addPermaMod(modId, false) }
        }

        // --- Flux ---
        runCatching {
            variant.numFluxVents = entry.vents.coerceAtLeast(0)
            variant.numFluxCapacitors = entry.capacitors.coerceAtLeast(0)
        }

        // --- Weapon groups ---
        applyWeaponGroups(variant, entry)
    }

    /**
     * Fills the hull's station-module slots.
     *
     * A multi-module ship keeps its modules on the *variant*, not on the hull -- the hull only
     * declares the slots they sit in -- so a variant built from an empty one has none at all, and the
     * ship lands in the fleet as its bare core hull with every module missing. That is what this
     * fixes.
     *
     * The layout comes from the template when it recorded one and from the hull's own stock variant
     * otherwise, which is what lets templates written before modules were tracked start working again
     * without the ship having to be removed and re-added.
     *
     * Slot ids are checked against the hull the ship is actually being built on -- the (D) version by
     * this point, if D-mods swapped it. The engine reads this map back without checking that the slot
     * exists, so a stale id is not an empty module, it is a crash the next time anything draws the
     * ship.
     *
     * A module id the refit bench left behind is never used, only replaced by the hull's own: see
     * [Catalog.isStableModuleId] for why such an id can name another ship's module.
     */
    private fun installModules(variant: ShipVariantAPI, entry: ShipEntry, warnings: MutableList<String>) {
        val slots = Catalog.moduleSlotIds(runCatching { variant.hullSpec }.getOrNull())
        if (slots.isEmpty()) return

        // Looked up under the template's own hull id: a (D) hull has no stock variants of its own to
        // borrow a layout from, and its module slots are the base hull's anyway.
        val defaults = Catalog.defaultModules(entry.hullId)

        val wanted = LinkedHashMap<String, String>()
        for (slotId in slots) {
            val chosen = entry.modules[slotId]?.trim().orEmpty().let { fromTemplate ->
                when {
                    fromTemplate.isEmpty() -> defaults[slotId]
                    !Catalog.isStableModuleId(fromTemplate) -> {
                        log.info("StarterPack: ignored refit-bench module id '$fromTemplate' on '${entry.hullId}'")
                        defaults[slotId]
                    }
                    Catalog.variantExists(fromTemplate) -> fromTemplate
                    // A named module from a mod that is now off falls back to the hull's own rather
                    // than leaving the slot empty: half a ship is a worse answer than a stock module.
                    else -> {
                        warnings += "Module '$fromTemplate' on '${entry.hullId}' is not in your mod " +
                            "list -- the hull's own module was used instead."
                        defaults[slotId]
                    }
                }
            }
            if (chosen != null && Catalog.variantExists(chosen)) wanted[slotId] = chosen
        }

        val unfilled = slots.size - wanted.size
        if (unfilled > 0) {
            warnings += "'${entry.hullId}' has $unfilled module slot(s) nothing in this mod list can " +
                "fill -- it was built without those modules."
        }
        if (wanted.isEmpty()) return

        // getStationModules() hands back the variant's live map, and that map is where the engine
        // reads the layout from. setModuleVariant is not the way in here: it exists to override a
        // module with a *custom* variant and does nothing at all when handed a stock one.
        runCatching { variant.stationModules.putAll(wanted) }.onFailure {
            warnings += "Could not install modules on '${entry.hullId}': ${it.message}"
            return
        }

        // --- Refitted modules ---
        // Here setModuleVariant *is* the way in, because what it is handed is a custom variant. It
        // keeps the object on the ship -- and in the save -- so nothing has to find it by id again.
        for ((slotId, stockId) in wanted) {
            val loadout = entry.moduleLoadouts[slotId] ?: continue
            val label = "'${entry.hullId}' module ${slots.indexOf(slotId) + 1}"
            val module = buildModuleVariant(loadout, stockId, label, warnings) ?: continue
            runCatching { variant.setModuleVariant(slotId, module) }.onFailure {
                warnings += "Could not fit the refitted $label: ${it.message}"
            }
        }
    }

    /**
     * Builds one refitted module from its stored loadout.
     *
     * The variant keeps the stock module's id, as the game's own refit does with a module: anything
     * that looks the module up by id still finds a real one of the right hull. A loadout recorded on
     * a different hull -- the mod has since changed what goes in this slot -- is not forced onto the
     * new one, whose slot ids mean something else; the module keeps its standard loadout instead.
     */
    private fun buildModuleVariant(
        loadout: ShipEntry,
        stockId: String,
        label: String,
        warnings: MutableList<String>,
    ): ShipVariantAPI? {
        val stock = Catalog.variant(stockId) ?: return null
        val hullSpec = runCatching { stock.hullSpec }.getOrNull() ?: return null
        if (loadout.hullId.isNotBlank() && loadout.hullId != hullSpec.hullId) {
            warnings += "$label is a different part than when it was refitted -- it kept its standard loadout."
            return null
        }
        val module = runCatching { Global.getSettings().createEmptyVariant(stockId, hullSpec) }.getOrElse {
            warnings += "Could not build the refitted $label: ${it.message}"
            return null
        }
        module.source = VariantSource.REFIT
        runCatching { module.setVariantDisplayName(stock.displayName) }
        runCatching { stock.tags?.toList()?.forEach { module.addTag(it) } }
        fitLoadout(module, loadout, hullSpec, label, warnings)
        return module
    }

    /**
     * Installs the template's weapon groups, or lets the engine work them out.
     *
     * Auto-generation is the default because hand-maintained groups rot the moment you change a
     * weapon, and the engine's grouping is what the refit screen would have given you anyway. An
     * explicit group list is honoured verbatim, with any weapon it forgot swept into a group at the
     * end -- an unassigned weapon is one you cannot fire.
     */
    private fun applyWeaponGroups(variant: ShipVariantAPI, entry: ShipEntry) {
        if (entry.weaponGroups.isEmpty()) {
            runCatching { variant.autoGenerateWeaponGroups() }
            return
        }
        runCatching {
            for (group in entry.weaponGroups) {
                val type = if (group.mode == WeaponGroup.ALTERNATING) {
                    WeaponGroupType.ALTERNATING
                } else {
                    WeaponGroupType.LINKED
                }
                val spec = WeaponGroupSpec(type)
                spec.isAutofireOnByDefault = group.autofire
                group.slots.filter { variant.getWeaponId(it) != null }.forEach { spec.addSlot(it) }
                if (spec.slots.isNotEmpty()) variant.addWeaponGroup(spec)
            }
            if (variant.hasUnassignedWeapons()) variant.assignUnassignedWeapons()
        }.onFailure {
            runCatching { variant.autoGenerateWeaponGroups() }
        }
    }

    /**
     * Puts a built ship into the hold as a mothballed hull.
     *
     * `CargoAPI.addMothballedShip` only takes a variant *id*, which cannot name a variant we built at
     * runtime, so the member goes straight into the mothballed fleet data instead. That list needs a
     * faction before it can be touched, and on a brand-new campaign it may not have one yet.
     */
    private fun addMothballed(cargo: CargoAPI, member: FleetMemberAPI): Boolean {
        // Unconditional and defensive: getMothballedShips() is documented as requiring init first and
        // is free to throw rather than return null, so there is nothing safe to test beforehand.
        // Initialising an already-initialised list is a no-op.
        runCatching { cargo.initMothballedShips(Factions.PLAYER) }
        return runCatching {
            member.repairTracker.isMothballed = true
            cargo.mothballedShips.addFleetMember(member)
            true
        }.getOrDefault(false)
    }

    // --- Cargo ---------------------------------------------------------------------------------

    private fun clearCargo(cargo: CargoAPI) {
        runCatching { cargo.clear() }
    }

    private fun applyCargo(cargo: CargoAPI, spec: CargoSpec, warnings: MutableList<String>): Int {
        var stacks = 0

        for ((id, quantity) in spec.commodities) {
            if (quantity <= 0f) continue
            if (Global.getSettings().getCommoditySpec(id) == null) {
                warnings += "Unknown commodity '$id' -- skipped."
                continue
            }
            runCatching { cargo.addCommodity(id, quantity); stacks++ }
        }
        for ((id, count) in spec.weapons) {
            if (count <= 0) continue
            if (Catalog.weaponSpec(id) == null) {
                warnings += "Unknown weapon '$id' in cargo -- skipped."
                continue
            }
            runCatching { cargo.addWeapons(id, count); stacks++ }
        }
        for ((id, count) in spec.fighters) {
            if (count <= 0) continue
            if (Catalog.wingSpec(id) == null) {
                warnings += "Unknown fighter wing '$id' in cargo -- skipped."
                continue
            }
            runCatching { cargo.addFighters(id, count); stacks++ }
        }
        for ((id, count) in spec.hullModSpecs) {
            if (count <= 0) continue
            if (Catalog.hullModSpec(id) == null) {
                warnings += "Unknown hullmod spec '$id' in cargo -- skipped."
                continue
            }
            runCatching { cargo.addHullmods(id, count); stacks++ }
        }
        for (item in spec.specials) {
            if (item.quantity <= 0 || item.id.isBlank()) continue
            if (Global.getSettings().getSpecialItemSpec(item.id) == null) {
                warnings += "Unknown special item '${item.id}' -- skipped."
                continue
            }
            runCatching {
                cargo.addSpecial(SpecialItemData(item.id, item.data.ifBlank { null }), item.quantity.toFloat())
                stacks++
            }
        }
        return stacks
    }

    // --- Abilities and hotbar ------------------------------------------------------------------

    /**
     * Teaches the player every ability the template needs.
     *
     * This has to happen before slots are written: the engine treats a slot holding an ability the
     * character does not know as empty, so the order is not cosmetic.
     */
    private fun grantAbilities(hotbar: Hotbar, warnings: MutableList<String>): Int {
        val characterData = Global.getSector()?.characterData ?: return 0
        val known = Catalog.entries(starterpack.catalog.CatalogKind.ABILITY).map { it.id }.toSet()
        var granted = 0
        for (abilityId in hotbar.abilitiesToGrant()) {
            // The catalogue comes from abilities.csv, so an id missing from it is genuinely undefined
            // rather than merely unusual -- adding it would leave a dead entry in the character data.
            if (known.isNotEmpty() && abilityId !in known) {
                warnings += "Unknown ability '$abilityId' -- not granted."
                continue
            }
            runCatching {
                characterData.addAbility(abilityId)
                // Vanilla's AddAbility rule command sets this alongside the grant; some content
                // checks the memory flag rather than the ability set.
                characterData.memoryWithoutUpdate?.set("\$ability:$abilityId", true, 0f)
                granted++
            }
        }
        return granted
    }

    /**
     * Switches the on/off abilities the template names to the state it wants at the start.
     *
     * After the grant, because the fleet only has an ability object for what the character knows.
     * An ability already in the wanted state is left alone, so nothing plays its switch-on effect
     * for no reason.
     */
    private fun applyStartStates(hotbar: Hotbar, fleet: CampaignFleetAPI, warnings: MutableList<String>) {
        for ((abilityId, wantOn) in hotbar.startOn) {
            runCatching {
                if (!fleet.hasAbility(abilityId)) fleet.addAbility(abilityId)
                val ability = fleet.getAbility(abilityId)
                if (ability == null) {
                    warnings += "Ability '$abilityId' could not be switched ${if (wantOn) "on" else "off"}: the fleet does not have it."
                    return@runCatching
                }
                val isOn = ability.isActiveOrInProgress
                if (wantOn && !isOn) ability.activate()
                if (!wantOn && isOn) ability.deactivate()
            }.onFailure {
                warnings += "Ability '$abilityId' could not be switched ${if (wantOn) "on" else "off"}: ${it.message}"
            }
        }
    }

    /**
     * Writes the hotbar.
     *
     * The engine exposes one bar at a time through [AbilitySlotsAPI], so this walks the bars, writing
     * each and restoring the player's original bar at the end. `getCurrSlotsCopy()` returns copies of
     * the *list*, but the [com.fs.starfarer.api.campaign.PersistentUIDataAPI.AbilitySlotAPI] objects
     * in it are live -- setting an id on one is what vanilla's own AddAbility does.
     */
    private fun applyHotbar(hotbar: Hotbar, warnings: MutableList<String>): Int {
        val slotsApi: AbilitySlotsAPI = Global.getSector()?.uiData?.abilitySlotsAPI ?: run {
            if (hotbar.assignedCount() > 0) warnings += "No ability bar available; hotbar was skipped."
            return 0
        }
        if (hotbar.assignedCount() == 0 && !hotbar.replaceExisting) return 0

        var written = 0
        val originalBar = runCatching { slotsApi.currBarIndex }.getOrDefault(0)
        runCatching {
            for (barIndex in 0 until Hotbar.BARS) {
                slotsApi.currBarIndex = barIndex
                val liveSlots = slotsApi.currSlotsCopy ?: continue
                for (slotIndex in 0 until minOf(Hotbar.SLOTS_PER_BAR, liveSlots.size)) {
                    val slot = liveSlots[slotIndex] ?: continue
                    val wanted = hotbar.slots[barIndex][slotIndex]
                    val wantedHyper = hotbar.hyperSlots[barIndex][slotIndex]

                    if (wanted == null) {
                        // Only blank a slot we were told to own. Without replaceExisting, a template
                        // that sets three slots leaves whatever the game put in the other seven.
                        if (hotbar.replaceExisting) {
                            slot.abilityId = null
                            slot.inHyperAbilityId = null
                        }
                        continue
                    }
                    slot.abilityId = wanted
                    slot.inHyperAbilityId = wantedHyper
                    written++
                }
            }
        }.onFailure {
            warnings += "Hotbar could not be fully written: ${it.message}"
        }
        runCatching { slotsApi.currBarIndex = originalBar }
        return written
    }
}
