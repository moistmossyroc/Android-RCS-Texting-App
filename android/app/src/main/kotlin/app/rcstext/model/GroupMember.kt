package app.rcstext.model

import app.rcstext.utils.looksLikeAddress
import app.rcstext.utils.normalizeAddress

/** Someone else in a chat. [color] is the one picked for this person, 0 when there is none. */
data class GroupMember(val address: String, val name: String, val color: Int = 0)

/** Messages only carry their sender's name, or the number when there is no name. Null when two people share the name. */
fun List<GroupMember>.sentBy(sender: String): GroupMember? =
    if (looksLikeAddress(sender)) firstOrNull { it.address == normalizeAddress(sender) }
    else singleOrNull { it.name.equals(sender.trim(), ignoreCase = true) }
