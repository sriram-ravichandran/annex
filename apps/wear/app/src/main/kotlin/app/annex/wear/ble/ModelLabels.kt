package app.annex.wear.ble

// Public model identifiers only. Bluetooth names may include the owner's name.
internal fun watchLabel(model: String): String {
    val code = model.trim().uppercase().take(7)
    return when (code) {
        "SM-R860", "SM-R865", "SM-R870", "SM-R875" -> "Galaxy Watch 4"
        "SM-R880", "SM-R885", "SM-R890", "SM-R895" -> "Galaxy Watch 4 Classic"
        "SM-R900", "SM-R905", "SM-R910", "SM-R915" -> "Galaxy Watch 5"
        "SM-R920", "SM-R925" -> "Galaxy Watch 5 Pro"
        "SM-R930", "SM-R935", "SM-R940", "SM-R945" -> "Galaxy Watch 6"
        "SM-R950", "SM-R955", "SM-R960", "SM-R965" -> "Galaxy Watch 6 Classic"
        "SM-L300", "SM-L305", "SM-L310", "SM-L315" -> "Galaxy Watch 7"
        "SM-L705" -> "Galaxy Watch Ultra"
        else -> model.trim().take(48).ifBlank { "Wear OS watch" }
    }
}

internal fun phoneLabel(name: String?): String =
    name?.takeIf { it.length <= 48 && it.startsWith("iPhone ") &&
        it.all { c -> c.isLetterOrDigit() || c in " ().,-" } } ?: "iPhone"
