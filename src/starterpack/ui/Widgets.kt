package starterpack.ui

import com.fs.starfarer.api.Global
import com.fs.starfarer.api.combat.WeaponAPI
import com.fs.starfarer.api.graphics.SpriteAPI
import com.fs.starfarer.api.ui.Alignment
import com.fs.starfarer.api.ui.ButtonAPI
import com.fs.starfarer.api.ui.CustomPanelAPI
import com.fs.starfarer.api.ui.CutStyle
import com.fs.starfarer.api.ui.TextFieldAPI
import com.fs.starfarer.api.ui.TooltipMakerAPI
import com.fs.starfarer.api.ui.UIComponentAPI
import com.fs.starfarer.api.ui.UIPanelAPI
import com.fs.starfarer.api.util.Misc
import org.lwjgl.opengl.GL11
import starterpack.catalog.CatalogEntry
import starterpack.uiframework.CustomPanel
import starterpack.uiframework.Font
import starterpack.uiframework.Tooltip
import starterpack.uiframework.TooltipMakerPanel
import starterpack.uiframework.anchorInTopLeftOfParent
import starterpack.uiframework.bottom
import starterpack.uiframework.centerX
import starterpack.uiframework.centerY
import starterpack.uiframework.drawBorder
import starterpack.uiframework.getFontPath
import starterpack.uiframework.left
import starterpack.uiframework.onClick
import starterpack.uiframework.right
import starterpack.uiframework.top
import java.awt.Color

/**
 * The small vocabulary every tab is built from.
 *
 * The editor's content is tens of rows, not thousands, so everything here rebuilds wholesale rather
 * than being pooled and rebound. That is a deliberate trade: a full rebuild per click is invisible at
 * this size and removes an entire class of stale-view bugs that a mutable widget tree would invite.
 * The one place it would not hold -- the 1,800-entry weapon list -- is handled by capping the picker
 * instead, see [PickerOverlay].
 */

val DANGER: Color = Color(235, 90, 90)
val GOOD: Color = Color(120, 220, 130)

// --- Layout ------------------------------------------------------------------------------------

/**
 * Adds a scrolling element the way the engine expects: **create, fill, then add**.
 *
 * The DSL's `TooltipMakerPanel` calls `addUIElement` before running its builder, so the scroller is
 * wired up against content that is still empty and ends up with no scroll range at all. The overflow
 * then draws straight past the panel edge, because Starsector panels don't clip -- only scrollers do.
 * Filling before adding is what vanilla does everywhere and what makes it work.
 */
fun CustomPanelAPI.scrollingElement(
    width: Float,
    height: Float,
    builder: TooltipMakerAPI.() -> Unit,
): TooltipMakerAPI {
    val element = createUIElement(width, height, true)
    element.builder()
    addUIElement(element).inTL(0f, 0f)
    return element
}

/** A plain, non-scrolling element filling the panel. */
fun CustomPanelAPI.staticElement(
    width: Float,
    height: Float,
    builder: TooltipMakerAPI.() -> Unit,
): TooltipMakerAPI = TooltipMakerPanel(width, height, false, builder)

// --- Buttons -----------------------------------------------------------------------------------

/**
 * A toggle-looking button used for tabs and list selection; [active] draws it checked.
 *
 * Deliberately uses the default checkbox font. `setAreaCheckboxFont` takes a font *path*, and only
 * the handful of fonts the engine has already loaded resolve through it -- anything else leaves the
 * label with a null font and the next `setText` throws deep inside the renderer. Buttons escape this
 * because the framework maps them to named setters like `setButtonFontOrbitron20()` instead of a
 * path, which is why a custom-font button works and a custom-font checkbox does not.
 */
fun UIPanelAPI.tabButton(
    x: Float, y: Float, width: Float, height: Float,
    label: String, active: Boolean,
    leftAlign: Boolean = false,
    onPress: () -> Unit,
): ButtonAPI? {
    var button: ButtonAPI? = null
    CustomPanel(width, height) {
        TooltipMakerPanel(width, height) {
            button = addAreaCheckbox(
                label, null,
                Misc.getBasePlayerColor(), Misc.getDarkPlayerColor(), Misc.getBrightPlayerColor(),
                width, height, 0f, leftAlign,
            ).apply {
                isChecked = active
                onClick(onPress)
            }
        }
    }.anchorInTopLeftOfParent(x, y)
    return button
}

fun UIPanelAPI.plainButton(
    x: Float, y: Float, width: Float, height: Float,
    label: String,
    color: Color = Misc.getBasePlayerColor(),
    enabled: Boolean = true,
    onPress: () -> Unit,
): ButtonAPI? {
    var button: ButtonAPI? = null
    CustomPanel(width, height) {
        TooltipMakerPanel(width, height) {
            button = addButton(
                label, null, color, Misc.getDarkPlayerColor(),
                Alignment.MID, CutStyle.TL_BR, width, height, 0f,
            ).apply {
                isEnabled = enabled
                onClick(onPress)
            }
        }
    }.anchorInTopLeftOfParent(x, y)
    return button
}

/** A button inside a flowing [TooltipMakerAPI], for use in scrolling column layouts. */
fun TooltipMakerAPI.flowButton(
    label: String,
    width: Float,
    height: Float = 24f,
    pad: Float = 4f,
    color: Color = Misc.getBasePlayerColor(),
    enabled: Boolean = true,
    onPress: () -> Unit,
): ButtonAPI = addButton(
    label, null, color, Misc.getDarkPlayerColor(),
    Alignment.MID, CutStyle.TL_BR, width, height, pad,
).apply {
    isEnabled = enabled
    onClick(onPress)
}

fun TooltipMakerAPI.checkboxRow(
    label: String,
    checked: Boolean,
    width: Float,
    height: Float = 22f,
    pad: Float = 4f,
    onToggle: () -> Unit,
): ButtonAPI = addAreaCheckbox(
    label, null,
    Misc.getBasePlayerColor(), Misc.getDarkPlayerColor(), Misc.getBrightPlayerColor(),
    width, height, pad, true,
).apply {
    isChecked = checked
    onClick(onToggle)
}

/** [onPress] is last so a call site can pass it as a trailing lambda. */
class RowButton(
    val label: String,
    val color: Color = Misc.getBasePlayerColor(),
    val enabled: Boolean = true,
    /** Draw as a checkbox-style toggle rather than a push button. */
    val toggle: Boolean = false,
    val active: Boolean = false,
    /** Shown when the cursor rests on a push button. Explanations live here, not on the screen. */
    val tooltip: String? = null,
    val onPress: () -> Unit,
)

/**
 * Lays buttons out left-to-right in a fixed-width strip.
 *
 * [TooltipMakerAPI] only flows vertically, so a row of buttons has to be a positioned panel added
 * through `addCustom`.
 */
fun buttonRow(width: Float, height: Float, entries: List<RowButton>): CustomPanelAPI {
    val panel = Global.getSettings().createCustom(width, height, null)
    if (entries.isEmpty()) return panel
    val gap = 4f
    val each = (width - (entries.size - 1) * gap) / entries.size
    var x = 0f
    for (entry in entries) {
        if (entry.toggle) {
            panel.tabButton(x, 0f, each, height, entry.label, entry.active, onPress = entry.onPress)
        } else {
            val button = panel.plainButton(x, 0f, each, height, entry.label, entry.color, entry.enabled, entry.onPress)
            entry.tooltip?.let { button?.textTooltip(it) }
        }
        x += each + gap
    }
    return panel
}

/** [buttonRow] added straight into a flowing element. */
fun TooltipMakerAPI.buttons(width: Float, height: Float, pad: Float, entries: List<RowButton>) {
    addCustom(buttonRow(width, height, entries), pad)
}

// --- Composite rows ----------------------------------------------------------------------------

/**
 * A labelled slot: fixed-width label, a wide button showing the current value, and an optional clear
 * cross. This is the workhorse of the whole editor -- every hull, weapon, wing, hullmod and ability
 * choice is one of these.
 *
 * [value] is drawn greyed when [isEmpty], so an unfilled slot reads as unfilled at a glance rather
 * than as a thing called "(empty)".
 */
fun TooltipMakerAPI.pickerRow(
    label: String,
    value: String,
    width: Float,
    isEmpty: Boolean = false,
    labelWidth: Float = 150f,
    pad: Float = 3f,
    height: Float = 22f,
    onClear: (() -> Unit)? = null,
    onPick: () -> Unit,
) {
    addCustom(
        pickerRowPanel(label, value, width, isEmpty, labelWidth, height, onClear = onClear, onPick = onPick),
        pad,
    )
}

/**
 * [pickerRow] as a panel, with the extras the ship editor uses to make a row readable without
 * reading it: a colour strip and coloured label ([accent]), the thing's picture ([icon]), a short
 * figure after the button ([note], the ordnance cost) and the game's details on hover ([details]).
 *
 * [icon] null means the row has no picture column; a blank path keeps the column but leaves it
 * empty, so filled and unfilled rows line up. The same goes for [note].
 */
fun pickerRowPanel(
    label: String,
    value: String,
    width: Float,
    isEmpty: Boolean = false,
    labelWidth: Float = 150f,
    height: Float = 22f,
    accent: Color? = null,
    icon: String? = null,
    note: String? = null,
    details: CatalogEntry? = null,
    onClear: (() -> Unit)? = null,
    onPick: () -> Unit,
): CustomPanelAPI {
    val gap = 4f
    val clearWidth = if (onClear != null) 24f + gap else 0f
    val iconWidth = if (icon != null) height + gap else 0f
    val noteWidth = if (note != null) 52f + gap else 0f
    val labelGap = if (labelWidth > 0f) gap else 0f
    val buttonWidth = (width - labelWidth - labelGap - iconWidth - noteWidth - clearWidth).coerceAtLeast(60f)

    val panel = Global.getSettings().createCustom(width, height, null)
    val strip = if (accent != null) 8f else 0f
    if (accent != null) panel.colorStrip(0f, 0f, 3f, height, accent)
    if (labelWidth - strip > 4f) {
        panel.CustomPanel(labelWidth - strip, height) {
            TooltipMakerPanel(labelWidth - strip, height) {
                // A space rather than "": an empty para can come back sized to nothing, which throws
                // the rest of the row's layout out.
                addPara(label.ifBlank { " " }, accent ?: Misc.getGrayColor(), (height - 18f) / 2f)
            }
        }.anchorInTopLeftOfParent(strip, 0f)
    }

    var x = labelWidth + labelGap
    if (icon != null) {
        if (icon.isNotBlank()) panel.spriteBox(x, 0f, height, height, icon)
        x += iconWidth
    }
    val button = panel.plainButton(
        x, 0f, buttonWidth, height,
        value,
        color = if (isEmpty) Misc.getGrayColor() else Misc.getBasePlayerColor(),
        onPress = onPick,
    )
    details?.let { button?.entryTooltip(it) }
    x += buttonWidth + gap
    if (note != null) {
        if (note.isNotBlank()) {
            panel.CustomPanel(52f, height) {
                TooltipMakerPanel(52f, height) { addPara(note, Misc.getHighlightColor(), (height - 18f) / 2f) }
            }.anchorInTopLeftOfParent(x, 0f)
        }
        x += noteWidth
    }
    onClear?.let { clear ->
        panel.plainButton(x, 0f, 24f, height, "X", color = DANGER, enabled = !isEmpty, onPress = clear)
    }
    return panel
}

/**
 * A labelled number with -/+ steppers and an editable field.
 *
 * The field is bound through [FieldBindings] rather than read on submit, because Starsector text
 * fields have no change callback -- the only way to notice an edit is to poll, and the panel is
 * already ticking.
 */
fun TooltipMakerAPI.intRow(
    label: String,
    value: Int,
    width: Float,
    bindings: FieldBindings,
    min: Int = 0,
    max: Int = Int.MAX_VALUE,
    step: Int = 1,
    labelWidth: Float = 150f,
    pad: Float = 3f,
    /**
     * Run after a stepper press, but *not* after a keystroke.
     *
     * Steppers change the number the field is displaying, so the view has to be rebuilt to show it.
     * Typing must not rebuild -- recreating the field mid-word would drop the caret and make the box
     * unusable -- so the text binding commits to the model and leaves the view alone.
     */
    onStepped: () -> Unit = {},
    /** Adds a trailing remove cross. Used by the cargo lists, where a row can be deleted outright. */
    onRemove: (() -> Unit)? = null,
    onChange: (Int) -> Unit,
) {
    addCustom(
        intRowPanel(
            label, value, width, bindings, min, max, step, labelWidth,
            onStepped = onStepped, onRemove = onRemove, onChange = onChange,
        ),
        pad,
    )
}

/** [intRow] as a panel. [icon] puts the thing's picture in front of the label; [details] is its hover text. */
fun intRowPanel(
    label: String,
    value: Int,
    width: Float,
    bindings: FieldBindings,
    min: Int = 0,
    max: Int = Int.MAX_VALUE,
    step: Int = 1,
    labelWidth: Float = 150f,
    height: Float = 22f,
    icon: String? = null,
    onStepped: () -> Unit = {},
    onRemove: (() -> Unit)? = null,
    onChange: (Int) -> Unit,
): CustomPanelAPI {
    val gap = 4f
    val stepWidth = 26f
    val removeWidth = if (onRemove != null) 24f + gap else 0f
    val fieldWidth =
        (width - labelWidth - stepWidth * 2 - gap * 3 - removeWidth).coerceIn(50f, 140f)

    val panel = Global.getSettings().createCustom(width, height, null)
    val labelX = if (icon != null) height + 6f else 0f
    if (!icon.isNullOrBlank()) panel.spriteBox(0f, 0f, height, height, icon)
    panel.CustomPanel(labelWidth - labelX, height) {
        TooltipMakerPanel(labelWidth - labelX, height) {
            addPara(label, if (icon != null) Misc.getTextColor() else Misc.getGrayColor(), (height - 18f) / 2f)
        }
    }.anchorInTopLeftOfParent(labelX, 0f)

    panel.plainButton(labelWidth + gap, 0f, stepWidth, height, "-", enabled = value > min) {
        onChange((value.toLong() - step).coerceIn(min.toLong(), max.toLong()).toInt())
        onStepped()
    }

    var field: TextFieldAPI? = null
    panel.CustomPanel(fieldWidth, height) {
        TooltipMakerPanel(fieldWidth, height) {
            field = addTextField(fieldWidth, height, getFontPath(Font.VICTOR_14), 0f).apply {
                text = value.toString()
                maxChars = 12
            }
        }
    }.anchorInTopLeftOfParent(labelWidth + gap + stepWidth + gap, 0f)

    val plusX = labelWidth + gap + stepWidth + gap + fieldWidth + gap
    panel.plainButton(plusX, 0f, stepWidth, height, "+") {
        onChange((value.toLong() + step).coerceIn(min.toLong(), max.toLong()).toInt())
        onStepped()
    }
    onRemove?.let { remove ->
        panel.plainButton(plusX + stepWidth + gap, 0f, 24f, height, "X", color = DANGER, onPress = remove)
    }

    field?.let { textField ->
        bindings.bind(textField) { text ->
            // Blank and garbage both mean "the user is mid-edit"; only commit a parseable number, and
            // never rewrite the field here -- that would fight the caret.
            val parsed = text.trim().toLongOrNull() ?: return@bind
            val clamped = parsed.coerceIn(min.toLong(), max.toLong()).toInt()
            if (clamped != value) onChange(clamped)
        }
    }
    return panel
}

/** A labelled free-text field, committed through [FieldBindings] on each change. */
fun TooltipMakerAPI.textRow(
    label: String,
    value: String,
    width: Float,
    bindings: FieldBindings,
    labelWidth: Float = 150f,
    pad: Float = 3f,
    maxChars: Int = 64,
    onChange: (String) -> Unit,
) {
    val height = 22f
    val gap = 4f
    val fieldWidth = (width - labelWidth - gap).coerceAtLeast(80f)

    val panel = Global.getSettings().createCustom(width, height, null)
    panel.CustomPanel(labelWidth, height) {
        TooltipMakerPanel(labelWidth, height) { addPara(label, Misc.getGrayColor(), 2f) }
    }.anchorInTopLeftOfParent(0f, 0f)

    var field: TextFieldAPI? = null
    panel.CustomPanel(fieldWidth, height) {
        TooltipMakerPanel(fieldWidth, height) {
            field = addTextField(fieldWidth, height, getFontPath(Font.VICTOR_14), 0f).apply {
                text = value
                this.maxChars = maxChars
            }
        }
    }.anchorInTopLeftOfParent(labelWidth + gap, 0f)

    field?.let { textField -> bindings.bind(textField) { onChange(it) } }
    addCustom(panel, pad)
}

// --- Pictures, colour and columns ---------------------------------------------------------------
//
// The editor used to be rows of identical bars with a paragraph under each heading. These are what
// let a row say what it is without words: the thing's own sprite, the game's mount colours, a bar
// for the ordnance budget, and columns so a ship fits on one screen.

/** Costs are floats but almost always whole; show `12` rather than `12.0`. */
fun formatOp(op: Float): String =
    if (op % 1f == 0f) op.toInt().toString() else String.format("%.1f", op)

fun dim(color: Color, factor: Float): Color = Color(
    (color.red * factor).toInt().coerceIn(0, 255),
    (color.green * factor).toInt().coerceIn(0, 255),
    (color.blue * factor).toInt().coerceIn(0, 255),
)

/** The colour the refit screen paints a weapon slot of this type. */
fun mountColor(type: WeaponAPI.WeaponType?): Color = when (type) {
    WeaponAPI.WeaponType.BALLISTIC -> Misc.MOUNT_BALLISTIC
    WeaponAPI.WeaponType.ENERGY -> Misc.MOUNT_ENERGY
    WeaponAPI.WeaponType.MISSILE -> Misc.MOUNT_MISSILE
    WeaponAPI.WeaponType.HYBRID -> Misc.MOUNT_HYBRID
    WeaponAPI.WeaponType.SYNERGY -> Misc.MOUNT_SYNERGY
    WeaponAPI.WeaponType.COMPOSITE -> Misc.MOUNT_COMPOSITE
    WeaponAPI.WeaponType.UNIVERSAL -> Misc.MOUNT_UNIVERSAL
    else -> null
} ?: Misc.getGrayColor()

private fun fillRect(x: Float, y: Float, width: Float, height: Float, color: Color, alpha: Float) {
    GL11.glDisable(GL11.GL_TEXTURE_2D)
    GL11.glColor4f(color.red / 255f, color.green / 255f, color.blue / 255f, alpha)
    GL11.glRectf(x, y, x + width, y + height)
}

/** A solid bar of colour, used as the slot-type marker at the start of a weapon row. */
fun UIPanelAPI.colorStrip(x: Float, y: Float, width: Float, height: Float, color: Color) {
    CustomPanel(width, height) { plugin ->
        plugin.renderBelow { alpha ->
            val panel = plugin.customPanel
            fillRect(panel.left, panel.bottom, width, height, color, alpha)
        }
    }.anchorInTopLeftOfParent(x, y)
}

/** Paths the game was asked to load because it had not, so each is asked for once. */
private val requestedTextures = HashSet<String>()

/**
 * The sprite at a path, or null if there is none to draw.
 *
 * Hulls, weapons and hullmod icons are loaded when the game starts. Some pictures (ability icons)
 * may only be loaded once a campaign runs, so one that comes back empty is loaded and tried again.
 */
private fun loadedSprite(path: String): SpriteAPI? {
    if (path.isBlank()) return null
    fun usable(): SpriteAPI? = runCatching { Global.getSettings().getSprite(path) }.getOrNull()
        ?.takeIf { it.width > 0f && it.height > 0f && it.textureId != 0 }
    usable()?.let { return it }
    if (!requestedTextures.add(path)) return null
    runCatching { Global.getSettings().loadTexture(path) }
    return usable()
}

/**
 * A sprite drawn to fit a box, keeping its shape.
 *
 * Drawn by hand rather than through `addImage`, which stretches to the size it is given. Every
 * sprite used here (hulls, weapons, hullmod and cargo icons) is one the game loaded at startup; one
 * that will not draw is dropped after the first try instead of failing every frame.
 */
fun UIPanelAPI.spriteBox(
    x: Float, y: Float, width: Float, height: Float,
    spritePath: String,
    framed: Boolean = false,
    maxScale: Float = 1.5f,
) {
    val inset = if (framed) 4f else 0f
    val sprite: SpriteAPI? = loadedSprite(spritePath)?.also {
        val scale = minOf((width - inset * 2) / it.width, (height - inset * 2) / it.height, maxScale)
        runCatching { it.setSize(it.width * scale, it.height * scale) }
    }
    if (sprite == null && !framed) return

    var broken = false
    CustomPanel(width, height) { plugin ->
        if (framed) {
            plugin.renderBelow { alpha ->
                val panel = plugin.customPanel
                fillRect(panel.left, panel.bottom, width, height, Color.BLACK, 0.45f * alpha)
                val edge = Misc.getDarkPlayerColor()
                GL11.glColor4f(edge.red / 255f, edge.green / 255f, edge.blue / 255f, alpha)
                drawBorder(panel.left, panel.top, panel.right, panel.bottom)
            }
        }
        if (sprite != null) {
            plugin.render { alpha ->
                if (broken) return@render
                val panel = plugin.customPanel
                runCatching {
                    GL11.glEnable(GL11.GL_TEXTURE_2D)
                    sprite.setAlphaMult(alpha)
                    sprite.renderAtCenter(panel.centerX, panel.centerY)
                    GL11.glDisable(GL11.GL_TEXTURE_2D)
                }.onFailure { broken = true }
            }
        }
    }.anchorInTopLeftOfParent(x, y)
}

/**
 * A budget drawn as a bar: how much of [total] is [used], with [text] written across it. Turns red
 * past the limit, so "over budget" needs no sentence.
 */
fun TooltipMakerAPI.meterBar(width: Float, used: Float, total: Float, text: String, pad: Float, height: Float = 22f) {
    val over = used > total
    val fraction = if (total <= 0f) (if (used > 0f) 1f else 0f) else (used / total).coerceIn(0f, 1f)
    val holder = Global.getSettings().createCustom(width, height, null)
    holder.CustomPanel(width, height) { plugin ->
        plugin.renderBelow { alpha ->
            val panel = plugin.customPanel
            fillRect(panel.left, panel.bottom, width, height, Color.BLACK, 0.45f * alpha)
            val fill = if (over) DANGER else Misc.getBasePlayerColor()
            fillRect(panel.left, panel.bottom, width * fraction, height, fill, 0.45f * alpha)
            val edge = if (over) DANGER else Misc.getBasePlayerColor()
            GL11.glColor4f(edge.red / 255f, edge.green / 255f, edge.blue / 255f, alpha)
            drawBorder(panel.left, panel.top, panel.right, panel.bottom)
        }
        TooltipMakerPanel(width, height) {
            addPara(text, if (over) DANGER else Misc.getHighlightColor(), (height - 18f) / 2f)
                .setAlignment(Alignment.MID)
        }
    }.anchorInTopLeftOfParent(0f, 0f)
    addCustom(holder, pad)
}

/** One line of text as a panel, for sitting beside other panels in [columns]. */
fun notePanel(width: Float, height: Float, text: String, color: Color = Misc.getGrayColor()): CustomPanelAPI {
    val holder = Global.getSettings().createCustom(width, height, null)
    holder.CustomPanel(width, height) {
        TooltipMakerPanel(width, height) { addPara(text, color, (height - 18f) / 2f) }
    }.anchorInTopLeftOfParent(0f, 0f)
    return holder
}

/**
 * A column of flowing rows as one panel, as tall as what was put in it.
 *
 * Filled before it is sized and added, the same order [scrollingElement] needs.
 */
fun flowColumn(width: Float, builder: TooltipMakerAPI.() -> Unit): CustomPanelAPI {
    val panel = Global.getSettings().createCustom(width, 10f, null)
    val element = panel.createUIElement(width, 10f, false)
    element.builder()
    val height = runCatching { element.heightSoFar }.getOrDefault(10f).coerceAtLeast(1f)
    // Both get the real height: a panel only hands clicks to what lies inside its own box.
    panel.position.setSize(width, height)
    element.position.setSize(width, height)
    panel.addUIElement(element).inTL(0f, 0f)
    return panel
}

/** Lays panels out left to right as one row of the flow. */
fun TooltipMakerAPI.columns(pad: Float, gap: Float, panels: List<CustomPanelAPI>) {
    if (panels.isEmpty()) return
    val width = panels.sumOf { it.position.width.toDouble() }.toFloat() + gap * (panels.size - 1)
    val height = panels.maxOf { it.position.height }
    val row = Global.getSettings().createCustom(width, height, null)
    var x = 0f
    for (panel in panels) {
        row.addComponent(panel).inTL(x, 0f)
        x += panel.position.width + gap
    }
    addCustom(row, pad)
}

/**
 * A list entry with a picture: the sprite in a frame, the title on the button that selects it, and
 * one or two grey lines under it. Used for the template and snapshot lists.
 */
fun TooltipMakerAPI.thumbRow(
    width: Float,
    sprite: String,
    title: String,
    subtitle: String,
    selected: Boolean,
    subtitleLines: Int = 1,
    pad: Float = 5f,
    onSelect: () -> Unit,
) {
    val thumb = 46f
    val gap = 6f
    val subtitleH = 18f * subtitleLines + 2f
    val height = maxOf(thumb, 25f + subtitleH)
    val textW = width - thumb - gap
    val panel = Global.getSettings().createCustom(width, height, null)
    panel.spriteBox(0f, 0f, thumb, thumb, sprite, framed = true)
    panel.tabButton(thumb + gap, 0f, textW, 24f, title, selected, leftAlign = true, onPress = onSelect)
    panel.CustomPanel(textW - 4f, subtitleH) {
        TooltipMakerPanel(textW - 4f, subtitleH) { addPara(subtitle, Misc.getGrayColor(), 2f) }
    }.anchorInTopLeftOfParent(thumb + gap + 4f, 25f)
    addCustom(panel, pad)
}

/** A row of framed sprites, as many as fit, with "+N" when there are more: a fleet at a glance. */
fun TooltipMakerAPI.spriteStrip(width: Float, sprites: List<String>, size: Float = 56f, pad: Float = 6f) {
    if (sprites.isEmpty()) return
    val gap = 6f
    val room = ((width + gap) / (size + gap)).toInt().coerceAtLeast(1)
    val shown = if (sprites.size > room) room - 1 else sprites.size
    val panel = Global.getSettings().createCustom(width, size, null)
    var x = 0f
    for (sprite in sprites.take(shown)) {
        panel.spriteBox(x, 0f, size, size, sprite, framed = true)
        x += size + gap
    }
    if (sprites.size > shown) {
        panel.CustomPanel(size, size) {
            TooltipMakerPanel(size, size) {
                addPara("+${sprites.size - shown}", Misc.getHighlightColor(), (size - 18f) / 2f)
            }
        }.anchorInTopLeftOfParent(x + 6f, 0f)
    }
    addCustom(panel, pad)
}

/** One line of text with a small picture in front of it. */
fun TooltipMakerAPI.iconLine(
    width: Float, sprite: String, text: String,
    color: Color = Misc.getTextColor(), height: Float = 28f, pad: Float = 3f,
) {
    val panel = Global.getSettings().createCustom(width, height, null)
    panel.spriteBox(0f, 0f, height, height, sprite)
    panel.CustomPanel(width - height - 8f, height) {
        TooltipMakerPanel(width - height - 8f, height) { addPara(text, color, (height - 18f) / 2f) }
    }.anchorInTopLeftOfParent(height + 8f, 0f)
    addCustom(panel, pad)
}

/** A plain-text hover box. */
fun UIComponentAPI.textTooltip(text: String, width: Float = 320f) {
    Tooltip(TooltipMakerAPI.TooltipLocation.BELOW, width) { addPara(text, 0f) }
}

/**
 * The game's own details for a catalogue entry, on hover: picture, type, source mod, cost and
 * description. Built by the engine only when the cursor lands, so it costs nothing until then.
 */
fun UIComponentAPI.entryTooltip(
    entry: CatalogEntry,
    width: Float = 340f,
    location: TooltipMakerAPI.TooltipLocation = TooltipMakerAPI.TooltipLocation.BELOW,
) {
    Tooltip(location, width) {
        if (entry.sprite.isNotBlank()) {
            runCatching { addImage(entry.sprite, width - 20f, 140f, 0f) }
        }
        addPara(entry.name, Misc.getHighlightColor(), 4f)
        addPara(entry.id, Misc.getGrayColor(), 2f)
        addPara("%s  |  %s", 4f, Misc.getBasePlayerColor(), entry.primary, entry.secondary)
        addPara("Source: %s", 2f, Misc.getBasePlayerColor(), entry.sourceMod)
        if (entry.opCost > 0f) {
            addPara("Ordnance points: %s", 2f, Misc.getHighlightColor(), formatOp(entry.opCost))
        }
        // The game's own text for the thing -- a hullmod's effect, a weapon's or hull's blurb.
        if (entry.description.isNotBlank() && entry.description != entry.secondary) {
            addPara(entry.description, Misc.getTextColor(), 6f)
        }
    }
}

// --- Chrome ------------------------------------------------------------------------------------

/** Opaque body plus a border, so a panel reads as a window over the drifting title screen. */
fun drawBackdrop(panel: CustomPanelAPI, alpha: Float, dim: Float = 0.35f) {
    val dark = Misc.getDarkPlayerColor()
    GL11.glDisable(GL11.GL_TEXTURE_2D)
    GL11.glColor4f(
        dark.red / 255f * dim, dark.green / 255f * dim, dark.blue / 255f * dim,
        0.97f * alpha,
    )
    GL11.glRectf(panel.left, panel.bottom, panel.right, panel.top)
    val base = Misc.getBasePlayerColor()
    GL11.glColor4f(base.red / 255f, base.green / 255f, base.blue / 255f, alpha)
    drawBorder(panel.left, panel.top, panel.right, panel.bottom)
}

/**
 * Polls text fields and pushes changes into the model.
 *
 * Starsector's [TextFieldAPI] exposes no listener, so an edit can only be noticed by comparing the
 * text to what it was last frame. Every rebuilt view registers its fields here and the panel's tick
 * walks them; [clear] on rebuild drops the old fields so a stale one can never write into the model
 * after the widget that owned it is gone.
 */
class FieldBindings {

    private class Binding(val field: TextFieldAPI, val onChange: (String) -> Unit) {
        var last: String = field.text.orEmpty()
    }

    private val bindings = ArrayList<Binding>()

    fun bind(field: TextFieldAPI, onChange: (String) -> Unit) {
        bindings += Binding(field, onChange)
    }

    fun clear() = bindings.clear()

    /** True if any field changed this frame, so the caller can decide whether to rebuild. */
    fun tick(): Boolean {
        var changed = false
        // Snapshot: an onChange may rebuild the view, which clears the live list mid-iteration.
        for (binding in ArrayList(bindings)) {
            val current = runCatching { binding.field.text.orEmpty() }.getOrDefault(binding.last)
            if (current != binding.last) {
                binding.last = current
                changed = true
                binding.onChange(current)
            }
        }
        return changed
    }

    /** Whether the caret is in one of our fields, so keyboard shortcuts can stand down. */
    fun anyFocused(): Boolean = bindings.any { runCatching { it.field.hasFocus() }.getOrDefault(false) }
}
