package ly.anoma.hex.keyboard

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import ly.anoma.hex.R
import kotlin.math.roundToInt

/** Horizontal strip atop the emoji panel showing Emoji Kitchen sticker combinations.
 * Appears only when Labs › Keyboard › Emoji Kitchen is on and the active app accepts images/stickers. */
internal class EmojiKitchenBar(
    context: Context,
    private val pick: (KitchenCombo) -> Unit,
) : HorizontalScrollView(context) {
    private val density = resources.displayMetrics.density
    private fun dp(n: Float) = (density * n).roundToInt()
    private fun color(id: Int) = context.getColor(id)

    private val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val pad = dp(6f)
        setPadding(pad, dp(4f), pad, dp(4f))
    }

    private var generation = 0
    private var lastFirst: String? = null
    private var lastSecond: String? = null

    init {
        isHorizontalScrollBarEnabled = false
        addView(row, LayoutParams(-2, -1))
    }

    fun reset() {
        lastFirst = null
        lastSecond = null
        showDefault()
    }

    fun onEmojiTapped(emoji: String) {
        val first = lastSecond ?: lastFirst
        if (first == null) {
            lastFirst = emoji
            lastSecond = null
            showFor(emoji, null)
        } else if (first == emoji) {
            lastFirst = emoji
            lastSecond = emoji
            showFor(emoji, emoji)
        } else {
            lastFirst = first
            lastSecond = emoji
            showFor(first, emoji)
        }
    }

    fun showDefault() {
        val gen = ++generation
        EmojiKitchen.loadIndexAsync(context) { idx ->
            val (recents, featured) = EmojiKitchenRecents.defaultFeed(
                EmojiKitchenRecents.recent(context),
                idx.popular(18),
            )
            post { if (gen == generation) render(recents, featured, gen) }
        }
    }

    private fun showFor(first: String, second: String?) {
        val gen = ++generation
        EmojiKitchen.loadIndexAsync(context) { idx ->
            val combos = idx.suggestions(first, second, 20)
            if (combos.isNotEmpty()) {
                post { if (gen == generation) render(combos, emptyList(), gen) }
            } else {
                val (recents, featured) = EmojiKitchenRecents.defaultFeed(
                    EmojiKitchenRecents.recent(context),
                    idx.popular(18),
                )
                post { if (gen == generation) render(recents, featured, gen) }
            }
        }
    }

    private fun render(primary: List<KitchenCombo>, secondary: List<KitchenCombo>, gen: Int) {
        row.removeAllViews()
        scrollTo(0, 0)
        val cellPx = dp(52f)
        val gap = dp(6f)
        val pad = dp(4f)
        fun addTile(combo: KitchenCombo, startMargin: Int) {
            val tile = FrameLayout(context).apply {
                background = tileShape()
                setPadding(pad, pad, pad, pad)
                isFocusable = true
                contentDescription = context.getString(R.string.keyboard_emoji_kitchen)
                setOnClickListener { pick(combo) }
            }
            val img = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            tile.addView(img, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            row.addView(tile, LinearLayout.LayoutParams(cellPx, cellPx).apply {
                if (startMargin > 0) marginStart = startMargin
            })
            val cached = EmojiKitchen.cachedThumb(combo)
            if (cached != null) {
                img.setImageBitmap(cached)
            } else {
                EmojiKitchen.fetchThumb(context, combo, cellPx) { bmp ->
                    if (bmp != null) post { if (gen == generation) img.setImageBitmap(bmp) }
                }
            }
        }

        for ((i, combo) in primary.withIndex()) {
            addTile(combo, if (i > 0) gap else 0)
        }
        if (primary.isNotEmpty() && secondary.isNotEmpty()) {
            val divider = View(context).apply {
                background = GradientDrawable().apply { cornerRadius = dp(1f).toFloat(); setColor(color(R.color.rule)) }
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            row.addView(divider, LinearLayout.LayoutParams(maxOf(1, dp(1f)), dp(32f)).apply {
                gravity = Gravity.CENTER_VERTICAL
                marginStart = dp(8f)
                marginEnd = dp(8f)
            })
        }
        for ((i, combo) in secondary.withIndex()) {
            val startMargin = when {
                i > 0 -> gap
                primary.isNotEmpty() -> 0
                else -> 0
            }
            addTile(combo, startMargin)
        }
    }

    private fun tileShape(): StateListDrawable {
        fun shape(c: Int) = GradientDrawable().apply { cornerRadius = dp(10f).toFloat(); setColor(color(c)) }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(R.color.pressed))
            addState(intArrayOf(), shape(R.color.key))
        }
    }

    companion object {
        const val HEIGHT = 60f
    }
}
