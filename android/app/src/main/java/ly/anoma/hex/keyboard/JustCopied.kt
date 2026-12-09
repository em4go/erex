package ly.anoma.hex.keyboard

/** Labs › Keyboard › Offer what I just copied (#3188): the text copied in the last 2 minutes, as a chip in the strip's
 * empty line where Keyboard tools would show. It reads only what Clipboard history already kept, never the clipboard, so
 * every copy Clipboard history skips (sensitive, Hex's own, a password or no-learning field) is never offered. */
internal object JustCopied {
    /** How long after its copy a text is offered, as Gboard's suggestion row does. */
    const val FRESH_MS = 2 * 60 * 1000L

    /** How many snippets from one copy the strip shows; the full text always has its own chip. */
    const val MAX_SNIPPETS = 4

    /** The newest kept text when it was copied in the last [FRESH_MS] before [now], and after [offered], the newest copy
     * already tapped, dismissed or typed past: each copy is offered once. A clock set back offers nothing. */
    fun fresh(items: List<CopiedText>, now: Long, offered: Long): CopiedText? =
        items.filterNot { it.isImage }.maxByOrNull { it.copiedAt }
            ?.takeIf { it.copiedAt > offered && now - it.copiedAt in 0 until FRESH_MS }

    /** Whether the strip offers a copy now: the lab, Clipboard history and Keyboard tools on, the strip free for the
     * tools ([busy] false) and not a password field. The field and the kept texts are read only once all of that holds,
     * so with the lab off nothing but the settings is read. */
    fun offer(enabled: Boolean, history: Boolean, tools: Boolean, busy: Boolean, secure: () -> Boolean,
              fresh: () -> CopiedText?): CopiedText? =
        if (!enabled || !history || !tools || busy || secure()) null else fresh()

    /** The chip's words: the text's first line that isn't blank, trimmed. */
    fun label(text: String) = ClipboardRules.preview(text).lineSequence().first()

    internal data class CopyOffer(val entities: List<ExtractedEntity>, val fullText: String) {
        /** The first snippet is the copy's main chip; without one the whole text is. */
        val paste get() = entities.firstOrNull()?.value ?: fullText
        val label get() = entities.firstOrNull()?.value ?: JustCopied.label(fullText)
        val extracted get() = entities.firstOrNull()
    }

    fun prepare(text: String): CopyOffer =
        CopyOffer(ClipboardExtract.extractAll(text).take(MAX_SNIPPETS), text)
}
