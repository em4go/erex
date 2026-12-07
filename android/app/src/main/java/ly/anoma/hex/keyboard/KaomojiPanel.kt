package ly.anoma.hex.keyboard

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import ly.anoma.hex.R
import ly.anoma.hex.useInter
import kotlin.math.roundToInt

/** Static catalog and recent-history store for Kaomoji (`¯\_(ツ)_/¯`, `(╯°□°)╯︵ ┻━┻`, etc.). */
internal object KaomojiCatalog {
    data class Category(val id: String, val labelRes: Int, val items: List<String>)

    val categories: List<Category> = listOf(
        Category("happy", R.string.keyboard_kaomoji_happy, listOf(
            "(◕‿◕)", "(◠‿◠)", "(✿◠‿◠)", "ヽ(´▽`)/", "(ﾉ◕ヮ◕)ﾉ*:･ﾟ✧", "٩(◕‿◕｡)۶",
            "(≧▽≦)", "(●'◡'●)", "(*^▽^*)", "o(*￣▽￣*)ブ", "(☆▽☆)", "(^‿^)",
            "(づ｡◕‿‿◕｡)づ", "ヾ(≧▽≦*)o", "(✧ω✧)", "(´｡• ᵕ •｡`)", "╰(*°▽°*)╯", "(＾▽＾)",
        )),
        Category("love", R.string.keyboard_kaomoji_love, listOf(
            "(｡♥‿♥｡)", "(♡°▽°♡)", "(づ￣ ³￣)づ", "( ˘ ³˘)♥", "(◍•ᴗ•◍)❤", "(´ε｀ )♡",
            "(灬º‿º灬)♡", "(♥ω♥*)", "(๑˃̵ᴗ˂̵)و♡", "(◕દ◕)", "(っ˘з(˘⌣˘ )", "( ˘ ³˘)❤",
            "♡(ŐωŐ人)", "(´∀｀)♡", "(♡˙︶˙♡)",
        )),
        Category("sad", R.string.keyboard_kaomoji_sad, listOf(
            "(T_T)", "(ಥ﹏ಥ)", "(｡•́︿•̀｡)", "(´；ω；`)", "(╥_╥)", "(っ˘̩╭╮˘̩)っ",
            "(;´༎ຶД༎ຶ`)", "(._.)", "(╯︵╰,)", "(μ_μ)", "(个_个)", "(っ- ‸ – ς)",
            "(｡╯︵╰｡)", "(´-﹏-`；)", "(ノ_<。)",
        )),
        Category("angry", R.string.keyboard_kaomoji_angry, listOf(
            "(ಠ_ಠ)", "(╯°□°)╯︵ ┻━┻", "┬─┬ノ( º _ ºノ)", "(╬ಠ益ಠ)", "(ง'̀-'́)ง", "(ノಠ益ಠ)ノ彡┻━┻",
            "ಠ╭╮ಠ", "(¬_¬)", "(•̀ᴗ•́)و", "(メ` ﾛ ´)", "凸(¬‿¬)", "(｀Д´)",
            "(￣^￣)", "(#｀皿´)", "┻━┻ ︵ヽ(`Д´)ﾉ︵ ┻━┻",
        )),
        Category("surprise", R.string.keyboard_kaomoji_surprise, listOf(
            "¯\\_(ツ)_/¯", "(・_・;)", "(⊙_⊙;)", "(°o°)", "(ﾟдﾟ；)", "(-_-;)",
            "(O_O;)", "Σ(°△°|||)", "(?_?)", "(・・?)", "(o_O)", "ヽ(°〇°)ﾉ",
            "(；一_一)", "(・_・ヾ", "┐(￣ヘ￣)┌",
        )),
        Category("cool", R.string.keyboard_kaomoji_cool, listOf(
            "(⌐■_■)", "( •_•)>⌐■-■", "(☞ﾟヮﾟ)☞", "☜(ﾟヮﾟ☜)", "(b ᵔ▽ᵔ)b", "ヾ(•ω•`)o",
            "(^-^)/", "m(_ _)m", "(¬‿¬)", "ʕ•ᴥ•ʔ", "(ᵔᴥᵔ)", "(▀̿Ĺ̯▀̿ ̿)",
            "(̿▀̿ ̿Ĺ̯̿̿▀̿ ̿)̄", "ᕙ(⇀‸↼‶)ᕗ", "(☞ ͡° ͜ʖ ͡°)☞",
        )),
    )

    const val MAX_RECENT = 24
    private const val PREFS = "kaomoji_recent"
    private const val KEY = "items"
    private const val SEP = "\u001F"

    fun recent(context: Context): List<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null)
            ?.split(SEP)
            ?.filter { it.isNotEmpty() }
            .orEmpty()

    fun record(context: Context, kaomoji: String) {
        val next = (listOf(kaomoji) + recent(context).filter { it != kaomoji }).take(MAX_RECENT)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, next.joinToString(SEP)).apply()
    }
}

/** In-keyboard Kaomoji picker that shares the emoji panel's slot and bottom bar. */
internal class KaomojiPanel(
    context: Context,
    private val learns: () -> Boolean,
    private val pick: (String) -> Unit,
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(n: Float) = (density * n).roundToInt()
    private fun color(id: Int) = context.getColor(id)

    private val tabs = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6f), 0, dp(6f), 0)
    }
    private val tabScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(tabs, LayoutParams(-2, -1))
    }
    private val grid = LinearLayout(context).apply {
        orientation = VERTICAL
        val pad = dp(6f)
        setPadding(pad, dp(4f), pad, dp(8f))
    }
    private val scroll = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        addView(grid, LayoutParams(-1, -2))
    }

    private var activeId: String = "happy"

    init {
        orientation = VERTICAL
        addView(tabScroll, LayoutParams(-1, dp(40f)))
        addView(View(context).apply { setBackgroundColor(color(R.color.rule)) }, LayoutParams(-1, maxOf(1, dp(0.5f))))
        addView(scroll, LayoutParams(-1, 0, 1f))
    }

    fun refresh() {
        val recents = KaomojiCatalog.recent(context)
        if (activeId == "recent" && recents.isEmpty()) activeId = KaomojiCatalog.categories.first().id
        buildTabs(recents.isNotEmpty())
        buildGrid(recents)
    }

    private fun buildTabs(hasRecents: Boolean) {
        tabs.removeAllViews()
        if (hasRecents) addTab("recent", context.getString(R.string.keyboard_kaomoji_recent))
        for (cat in KaomojiCatalog.categories) addTab(cat.id, context.getString(cat.labelRes))
    }

    private fun addTab(id: String, label: String) {
        val selected = id == activeId
        val tv = TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f)
            useInter(if (selected) 600 else 450)
            includeFontPadding = false
            gravity = Gravity.CENTER
            setTextColor(color(if (selected) R.color.ink else R.color.quiet))
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            background = if (selected) GradientDrawable().apply {
                cornerRadius = dp(8f).toFloat()
                setColor(color(R.color.key))
            } else null
            setOnClickListener {
                activeId = id
                refresh()
                scroll.scrollTo(0, 0)
            }
        }
        tabs.addView(tv, LayoutParams(-2, dp(30f)).apply { marginEnd = dp(4f) })
    }

    private fun buildGrid(recents: List<String>) {
        grid.removeAllViews()
        val items = if (activeId == "recent") recents
        else KaomojiCatalog.categories.firstOrNull { it.id == activeId }?.items.orEmpty()
        val cols = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 4 else 3
        val gap = dp(5f)
        for (rowItems in items.chunked(cols)) {
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (i in 0 until cols) {
                val item = rowItems.getOrNull(i)
                val cell = if (item != null) cellView(item) else View(context)
                row.addView(cell, LayoutParams(0, dp(42f), 1f).apply {
                    if (i > 0) marginStart = gap
                })
            }
            grid.addView(row, LayoutParams(-1, -2).apply { topMargin = gap })
        }
    }

    private fun cellView(kaomoji: String): TextView = TextView(context).apply {
        text = kaomoji
        val sp = when {
            kaomoji.length >= 15 -> 11f
            kaomoji.length >= 11 -> 12.5f
            else -> 14f
        }
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, sp)
        gravity = Gravity.CENTER
        maxLines = 1
        setSingleLine(true)
        includeFontPadding = false
        setTextColor(color(R.color.ink))
        setPadding(dp(4f), 0, dp(4f), 0)
        background = tileShape()
        isFocusable = true
        contentDescription = kaomoji
        setOnClickListener {
            if (learns()) KaomojiCatalog.record(context, kaomoji)
            pick(kaomoji)
        }
    }

    private fun tileShape(): StateListDrawable {
        fun shape(c: Int) = GradientDrawable().apply { cornerRadius = KeyboardMetrics.CORNER * density; setColor(color(c)) }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), shape(R.color.pressed))
            addState(intArrayOf(), shape(R.color.key))
        }
    }
}
