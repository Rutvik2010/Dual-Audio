package app.dualaudio.data

/**
 * Finds the delay between two headphones by asking which click came first, halving the range with
 * every answer. The delay has the app's usual direction: positive holds the second device back.
 */
data class GuidedSync(val low: Int, val high: Int) {
    val delayMs: Int get() = (low + high) / 2

    /** Below this the ear hears one click, so asking again would only collect guesses. */
    val isDone: Boolean get() = high - low <= 10

    val answersLeft: Int
        get() = if (isDone) 0 else 1 + heardFirst(secondDevice = true).answersLeft

    fun heardFirst(secondDevice: Boolean): GuidedSync =
        if (secondDevice) copy(low = delayMs) else copy(high = delayMs)
}
