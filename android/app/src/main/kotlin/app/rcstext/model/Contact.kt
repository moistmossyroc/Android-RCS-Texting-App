package app.rcstext.model

/** One number or address of a person in the phone's contacts. */
data class Contact(val name: String, val address: String, val label: String, val photoUri: String, val isMobile: Boolean = false)
