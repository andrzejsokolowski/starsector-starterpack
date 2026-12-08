package starterpack.ui

import com.fs.starfarer.api.campaign.RepLevel
import com.fs.starfarer.api.ui.Alignment
import com.fs.starfarer.api.ui.CustomPanelAPI
import com.fs.starfarer.api.ui.TooltipMakerAPI
import com.fs.starfarer.api.util.Misc
import starterpack.catalog.Catalog
import starterpack.catalog.CatalogKind
import starterpack.model.Template

/**
 * The character block: money, points, level, faction standings.
 *
 * Credits and level are *optional* in a way the other numbers are not, so they are text fields where
 * blank means "leave whatever the game gave me" rather than steppers with a zero. Points are additive
 * grants and zero genuinely means "grant none", so those are steppers.
 */
object CharacterTab {

    private const val LABEL_W = 230f
    private const val COLUMN_GAP = 16f

    /**
     * Ceiling on the point grants.
     *
     * Not a game limit -- the engine takes whatever it is handed -- and deliberately far above any
     * number anyone would type on purpose. It exists only so the steppers have something to clamp
     * against and so a field of digits cannot overflow an Int; "effectively infinite story points"
     * is a legitimate thing to want and the editor should not argue about it.
     */
    private const val MAX_POINTS = 9_999_999

    /** Five points a press: small enough to land on any of the game's thresholds, which are all multiples of five. */
    private const val REPUTATION_STEP = 5

    fun build(host: CustomPanelAPI, width: Float, height: Float) {
        host.scrollRegion(0f, 0f, width, height, "character.body") { body(width - 24f) }
    }

    private fun TooltipMakerAPI.body(inner: Float) {
        val template = SetupPanel.template ?: return

        // The character on the left, faction standings on the right. One below the other on a
        // window too narrow for both.
        val twoColumns = inner >= 1000f
        val columnW = if (twoColumns) (inner - COLUMN_GAP) / 2f else minOf(inner, 700f)
        val left = flowColumn(columnW) { character(template, columnW) }
        val right = flowColumn(columnW) { reputation(template, columnW) }
        if (twoColumns) {
            columns(0f, COLUMN_GAP, listOf(left, right))
        } else {
            addCustom(left, 0f)
            addCustom(right, 14f)
        }
        addSpacer(20f)
    }

    private fun TooltipMakerAPI.character(template: Template, width: Float) {
        addSectionHeading("Credits", Alignment.MID, 0f)
        textRow(
            "Credits", template.credits?.toString().orEmpty(), width, SetupPanel.bindings,
            labelWidth = LABEL_W, maxChars = 15,
        ) { text ->
            // Blank clears the override entirely rather than setting zero -- "don't touch my money"
            // and "take all my money" are different intentions and both need to be expressible.
            template.credits = text.trim().takeIf { it.isNotEmpty() }?.toLongOrNull()
            SetupPanel.markSaveNeeded()
        }
        addPara("Empty keeps the credits the game start gives you.", Misc.getGrayColor(), 2f)

        addSectionHeading("Points", Alignment.MID, 14f)
        intRow(
            "Skill points", template.skillPoints, width, SetupPanel.bindings,
            min = 0, max = MAX_POINTS, step = 1, labelWidth = LABEL_W,
            onStepped = { SetupPanel.markDirty() },
        ) { value ->
            template.skillPoints = value
            SetupPanel.markSaveNeeded()
        }
        intRow(
            "Story points", template.storyPoints, width, SetupPanel.bindings,
            min = 0, max = MAX_POINTS, step = 1, labelWidth = LABEL_W,
            onStepped = { SetupPanel.markDirty() },
        ) { value ->
            template.storyPoints = value
            SetupPanel.markSaveNeeded()
        }
        addPara("Added to the points you start with. Skills are yours to pick in game.", Misc.getGrayColor(), 2f)

        addSectionHeading("Level", Alignment.MID, 14f)
        textRow(
            "Character level", template.level?.toString().orEmpty(), width, SetupPanel.bindings,
            labelWidth = LABEL_W, maxChars = 4,
        ) { text ->
            template.level = text.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
            SetupPanel.markSaveNeeded()
        }
        addPara("Empty keeps your starting level.", Misc.getGrayColor(), 2f)
    }

    /**
     * One value for every faction, then single factions on top of it, each with its crest.
     *
     * The label carries the level the number lands on ("Pirates (Hostile)"), because -50 means
     * nothing at a glance and the level is what the game will show you.
     */
    private fun TooltipMakerAPI.reputation(template: Template, width: Float) {
        addSectionHeading("Reputation", Alignment.MID, 0f)
        checkboxRow("Set my standing with every faction", template.allReputation != null, width) {
            SetupPanel.edit { it.allReputation = if (it.allReputation == null) 0 else null }
        }
        template.allReputation?.let { value ->
            reputationRow("All factions", "", value, width) { template.allReputation = it }
        }

        for ((factionId, value) in LinkedHashMap(template.reputations)) {
            val entry = Catalog.lookup(CatalogKind.FACTION, factionId)
            reputationRow(
                entry?.name ?: factionId, entry?.sprite.orEmpty(), value, width,
                onRemove = { SetupPanel.edit { it.reputations.remove(factionId) } },
            ) { template.reputations[factionId] = it }
        }
        buttons(width, 22f, 6f, listOf(
            RowButton(
                "+ Add a faction",
                tooltip = "A faction added here gets its own standing instead of the one for all " +
                    "factions. Hidden factions such as the Remnant are only changed if you add them.",
            ) {
                val choices = Catalog.entries(CatalogKind.FACTION).filter { !template.reputations.containsKey(it.id) }
                SetupPanel.openPicker("Add a faction", choices) { entry ->
                    // Starts where "all factions" is, so adding one changes nothing until you move it.
                    SetupPanel.edit { it.reputations[entry.id] = it.allReputation ?: 0 }
                }
            },
        ))
        addPara(
            "From %s to %s: %s is hostile, %s neutral, %s cooperative.",
            6f, Misc.getGrayColor(), Misc.getHighlightColor(),
            "${Template.MIN_REPUTATION}", "${Template.MAX_REPUTATION}", "-50", "0", "100",
        )
        addPara(
            "A commission wins over these. While you serve a faction, the game keeps you hostile to " +
                "that faction's enemies.",
            Misc.getGrayColor(), 4f,
        )
    }

    private fun TooltipMakerAPI.reputationRow(
        label: String,
        crest: String,
        value: Int,
        width: Float,
        onRemove: (() -> Unit)? = null,
        onChange: (Int) -> Unit,
    ) {
        addCustom(intRowPanel(
            "$label (${levelName(value)})", value, width, SetupPanel.bindings,
            min = Template.MIN_REPUTATION, max = Template.MAX_REPUTATION, step = REPUTATION_STEP,
            labelWidth = LABEL_W + 30f, height = 24f, icon = crest,
            onStepped = { SetupPanel.markDirty() }, onRemove = onRemove,
        ) { changed ->
            onChange(changed)
            SetupPanel.markSaveNeeded()
        }, 3f)
    }

    private fun levelName(value: Int): String =
        runCatching { RepLevel.getLevelFor(value / 100f).displayName }.getOrDefault("$value")
}
