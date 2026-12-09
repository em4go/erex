package ly.anoma.hex.keyboard

/** Labs › Keyboard › Cursor speed: how far a finger slides on the space bar for each character and line the
 * cursor moves ([ly.anoma.hex.keyboard.SpaceGesture]). More travel is slower: Slow needs 1.5 times Normal's,
 * Fast 0.7. Normal is today's gesture. */
internal enum class CursorSpeed(val key: String, val scale: Float) {
    Slow("slow", 1.5f),
    Normal("normal", 1f),
    Fast("fast", 0.7f);

    companion object {
        val Default = Normal
        fun of(key: String?): CursorSpeed = entries.firstOrNull { it.key == key } ?: Default
    }
}
