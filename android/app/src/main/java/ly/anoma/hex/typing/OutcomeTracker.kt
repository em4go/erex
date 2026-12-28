package ly.anoma.hex.typing

/** How much frequency evidence each kind of commit carries. Text the person typed is the strongest
 * signal; choices the person made from suggestions or swipes are user intent but were conditioned
 * on what the keyboard offered, so they count less. Autocorrect output is never frequency evidence. */
internal object OutcomeTracker {
    const val TYPED = 1.0
    const val PICKED = 0.75
    const val SHORTCUT = 0.8
    const val SWIPE = 0.7
}
