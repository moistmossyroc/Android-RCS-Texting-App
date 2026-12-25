package app.rcstext.utils

import app.rcstext.model.GoogleSim
import app.rcstext.model.SimCard
import app.rcstext.model.SimChoice

/** Google's entry for a SIM. Null when name and number point at different ones: a guess could use the wrong number. */
fun matchGoogleSim(sim: SimCard, googleSims: List<GoogleSim>): GoogleSim? {
    val byName = googleSims.filter { it.name.equals(sim.name, ignoreCase = true) }.singleOrNull()
    val byNumber = googleSims.filter { it.number == sim.id }.singleOrNull()
    return if (byName != null && byNumber != null && byName != byNumber) null else byName ?: byNumber
}

/**
 * Which SIM a message leaves from. [preferred] lists SIM ids, most important first: this chat's own, the general one,
 * the one Google Messages uses for the chat, the one last used in it. With [onlyChosen] nothing ever moves to another SIM.
 */
fun chooseSim(known: List<SimCard>, preferred: List<Int>, onlyChosen: Boolean): SimChoice {
    val wanted = preferred.firstNotNullOfOrNull { id -> known.firstOrNull { it.id == id } } ?: known.firstOrNull { it.isAvailable }
    return SimChoice(wanted, wanted?.takeIf { it.isAvailable } ?: if (onlyChosen) null else known.firstOrNull { it.isAvailable })
}
