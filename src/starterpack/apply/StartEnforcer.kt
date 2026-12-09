package starterpack.apply

import com.fs.starfarer.api.EveryFrameScript
import com.fs.starfarer.api.Global
import com.fs.starfarer.api.campaign.CampaignFleetAPI

/**
 * Holds the template's faction standings and ability on/off states in place through the first
 * moments of a new game.
 *
 * A template is applied while the campaign is still being created. Things that only happen once
 * the game runs then undo part of it: a commission's first pass makes you hostile to its faction's
 * enemies (once, it keeps a list and does not repeat), and an ability refuses to switch while the
 * fleet is not in play yet. So what the template wants is set again, every frame, for a short
 * stretch of real play, and then left alone for good.
 *
 * The work to do is kept in the save as plain maps, never as an object of this mod, and the script
 * itself is transient: a save made in the middle of the stretch loads without StarterPack, and
 * with it the stretch simply continues.
 */
object StartEnforcer {

    /** Key in `sector.getPersistentData()`. Present only while there is still something to hold. */
    private const val PENDING_KEY = "\$starterpack_pending"
    private const val STANDINGS = "standings"
    private const val ABILITIES = "abilities"
    private const val DAYS = "days"

    /** In-game days of unpaused play the standings are held for. A day is about ten seconds. */
    private const val STANDING_DAYS = 0.5f

    /** Abilities are let go sooner, so switching one by hand right after the start is not fought. */
    private const val ABILITY_DAYS = 0.1f

    private val log = Global.getLogger(StartEnforcer::class.java)

    /** Called by the applier with what the template set. Does nothing when both are empty. */
    fun schedule(standings: Map<String, Float>, abilities: Map<String, Boolean>) {
        if (standings.isEmpty() && abilities.isEmpty()) return
        val sector = Global.getSector() ?: return
        val pending = HashMap<String, Any>()
        pending[STANDINGS] = HashMap(standings)
        pending[ABILITIES] = HashMap(abilities)
        pending[DAYS] = 0f
        sector.persistentData[PENDING_KEY] = pending
        resume()
    }

    /** Starts the script if the save still has work for it. Safe to call on every load. */
    @JvmStatic
    fun resume() {
        val sector = Global.getSector() ?: return
        if (!sector.persistentData.containsKey(PENDING_KEY)) return
        if (sector.hasTransientScript(Script::class.java)) return
        sector.addTransientScript(Script())
    }

    private class Script : EveryFrameScript {
        private var done = false
        private var reported = false

        override fun isDone(): Boolean = done

        /** Also while paused: a new game starts paused, and the first look should already be right. */
        override fun runWhilePaused(): Boolean = true

        override fun advance(amount: Float) {
            if (done) return
            val sector = Global.getSector()
            @Suppress("UNCHECKED_CAST")
            val pending = sector?.persistentData?.get(PENDING_KEY) as? MutableMap<String, Any>
            if (sector == null || pending == null) {
                done = true
                return
            }
            runCatching {
                var days = (pending[DAYS] as? Float) ?: 0f
                if (!sector.isPaused) days += sector.clock.convertToDays(amount)
                pending[DAYS] = days

                @Suppress("UNCHECKED_CAST")
                val standings = pending[STANDINGS] as? Map<String, Float> ?: emptyMap()
                @Suppress("UNCHECKED_CAST")
                val abilities = pending[ABILITIES] as? Map<String, Boolean> ?: emptyMap()

                val changed = holdStandings(standings)
                if (changed.isNotEmpty() && !reported) {
                    // Once is enough to learn who moved them; the same names every frame is noise.
                    reported = true
                    log.info("StarterPack: put back the standing with ${changed.joinToString(", ")} after the game start changed it.")
                }
                val fleet = sector.playerFleet
                if (fleet != null && days <= ABILITY_DAYS) holdAbilities(fleet, abilities, last = false)
                if (fleet != null && days > ABILITY_DAYS && pending[ABILITIES] != null) {
                    holdAbilities(fleet, abilities, last = true)
                    pending.remove(ABILITIES)
                }

                if (days > STANDING_DAYS) {
                    sector.persistentData.remove(PENDING_KEY)
                    done = true
                }
            }.onFailure {
                // Never worth a crash: give up and leave the campaign as it is.
                log.error("StarterPack: could not hold the starting standings and abilities.", it)
                sector.persistentData.remove(PENDING_KEY)
                done = true
            }
        }

        /** Sets every standing that is not where the template put it. Returns the factions changed. */
        private fun holdStandings(standings: Map<String, Float>): List<String> {
            val player = Global.getSector().playerFaction ?: return emptyList()
            val changed = ArrayList<String>()
            for ((factionId, wanted) in standings) {
                val now = runCatching { player.getRelationship(factionId) }.getOrNull() ?: continue
                if (kotlin.math.abs(now - wanted) > 0.001f) {
                    runCatching { player.setRelationship(factionId, wanted) }.onSuccess { changed += factionId }
                }
            }
            return changed
        }

        /**
         * Switches each ability to the wanted state if it is not there yet.
         *
         * An ability only switches when the game says it is usable, which is why this is tried
         * again each frame. On the [last] try the transponder is set directly if it still is not
         * right, and anything else that would not switch is named in the log.
         */
        private fun holdAbilities(fleet: CampaignFleetAPI, abilities: Map<String, Boolean>, last: Boolean) {
            for ((abilityId, wantOn) in abilities) {
                runCatching {
                    if (!fleet.hasAbility(abilityId)) fleet.addAbility(abilityId)
                    val ability = fleet.getAbility(abilityId) ?: return@runCatching
                    if (ability.isActiveOrInProgress != wantOn) {
                        if (wantOn) ability.activate() else ability.deactivate()
                    }
                    if (last && ability.isActiveOrInProgress != wantOn) {
                        if (abilityId == TRANSPONDER) {
                            fleet.isTransponderOn = wantOn
                        } else {
                            log.warn("StarterPack: ability '$abilityId' would not switch ${if (wantOn) "on" else "off"} at the start.")
                        }
                    }
                }
            }
        }
    }

    private const val TRANSPONDER = "transponder"
}
