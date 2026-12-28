package ly.anoma.hex

import android.content.Context
import android.os.LocaleList
import androidx.annotation.StringRes
import java.text.Normalizer
import java.util.Locale

/** One searchable setting: public UI copy and a stable page, never a value or an action. */
internal enum class SettingKind { Toggle, Choice, Action }

internal data class SettingsEntry(
    val id: String,
    val page: Page,
    @StringRes val section: Int? = null,
    @StringRes val title: Int,
    @StringRes val summary: Int? = null,
    val kind: SettingKind = SettingKind.Action,
    val keywords: List<String> = emptyList(),
    @StringRes val requires: Int? = null,
) {
    /** The page and, for Labs, its group: Labs › Keyboard. */
    fun path(context: Context): String {
        val pageTitle = context.getString(page.title)
        val sectionTitle = section?.let(context::getString)
        return if (sectionTitle != null) "$pageTitle › $sectionTitle" else pageTitle
    }
}

/** A search result with its display strings already resolved, so a key press does no resource lookups. */
internal class SettingsSearchHit(val entry: SettingsEntry, val title: String, val summary: String?, val path: String)

/** One catalog row with everything the search reads, normalized once per language. */
internal class SettingsSearchRow(
    val entry: SettingsEntry,
    val title: String,
    val summary: String?,
    val path: String,
    val normalizedTitle: String,
    val normalizedSummary: String,
    val normalizedSection: String,
    val normalizedPath: String,
    val normalizedWords: String,
) {
    /** The tokens one query must all find, in the order they are checked. */
    val haystack = "$normalizedTitle $normalizedSummary $normalizedSection $normalizedPath $normalizedWords"
}

/** The catalog's searchable text, built once and reused until the app's language changes. */
internal class SettingsSearchIndex(val locales: LocaleList, val rows: List<SettingsSearchRow>)

/** The settings and labs the search can find, grouped by page in sidebar order and then by title.
 * Add a row here whenever a setting is added; SettingsCatalogTest keeps ids unique and parents real. */
internal object SettingsCatalog {
    private val keywords: Map<String, List<String>> = mapOf(
        "Keyboard.settings_haptics" to listOf("vibracion", "vibrar", "haptics"),
        "Keyboard.settings_autocorrect" to listOf("corregir", "autocorreccion", "typo"),
        "Keyboard.settings_spatial" to listOf("espacial", "toque", "tap"),
        "Keyboard.settings_swipe" to listOf("deslizar", "swipe", "glide"),
        "Keyboard.settings_keyboard_layout" to listOf("disposicion", "layout", "qwerty", "idioma"),
        "Keyboard.settings_keyboard_height" to listOf("altura", "tamano", "height", "size"),
        "MyWords.my_words" to listOf("palabras", "tus palabras", "diccionario", "aprendidas", "atajos", "words", "lexicon"),
        "MyWords.personal_dictionary" to listOf("diccionario", "palabras", "atajos", "dictionary", "android"),
        "Keyboard.settings_popups" to listOf("vista previa", "popup", "tecla"),
        "Keyboard.settings_auto_capitalisation" to listOf("mayusculas", "capitalizacion", "capital"),
        "Keyboard.settings_swear_words" to listOf("insultos", "palabrotas", "swear"),
        "Dictation.settings_style" to listOf("estilo", "tono", "style"),
        "Dictation.settings_dictation_language" to listOf("idioma", "language", "espanol"),
        "Dictation.settings_translate" to listOf("traducir", "traduccion", "translate"),
        "Dictation.settings_clean" to listOf("limpiar", "muletillas", "clean"),
        "Dictation.dictation_vocabulary" to listOf("vocabulario", "nombres", "terminos"),
        "Dictation.dictation_sounds" to listOf("sonido", "tono", "sound"),
        "Dictation.dictation_sound" to listOf("sonido", "tono", "sound"),
        "Dictation.words_replacements" to listOf("reemplazos", "palabras", "replacements"),
        "Dictation.words_file" to listOf("archivo", "palabras", "file"),
        "Dictation.model_title" to listOf("modelo", "voz", "descarga", "speech", "cohere", "nano"),
        "Labs.fast_english" to listOf("modelo", "ingles", "voz", "descarga"),
        "Labs.tiny_asr_spanish" to listOf("tinyasr", "espanol", "modelo", "voz", "rapido", "descarga"),
        "Labs.pick_model" to listOf("modelo", "telefono", "rendimiento"),
        "Labs.listen_for_language" to listOf("idioma", "automatico", "escucha"),
        "Labs.learn_fixes" to listOf("correcciones", "aprender", "fixes"),
        "Labs.field_words" to listOf("campo", "palabras", "nombres", "terminos", "dictado"),
        "Labs.learn_fixes_delete" to listOf("borrar", "aprendido", "correcciones"),
        "Labs.quick_dictation" to listOf("ajustes rapidos", "dictar", "quick"),
        "Labs.speech_recognizer" to listOf("reconocimiento", "voz", "apps"),
        "Labs.auto_stop_dictation" to listOf("silencio", "parar", "automatico", "hablar"),
        "Labs.speech_requests" to listOf("voz", "apps", "microfono"),
        "Labs.signature" to listOf("firma", "signature"),
        "Labs.letter_symbols" to listOf("simbolos", "symbols"),
        "Labs.number_row" to listOf("numeros", "fila", "number"),
        "Labs.local_currency" to listOf("moneda", "divisa", "euro"),
        "Labs.emoji_suggestions" to listOf("emoji", "emojis", "sugerencias"),
        "Labs.emoji_search" to listOf("emoji", "emojis", "buscar"),
        "Labs.emoji_kitchen" to listOf("emoji", "emojis", "stickers"),
        "Labs.keyboard_tools" to listOf("herramientas", "barra", "tools"),
        "Labs.tools_between_words" to listOf("herramientas", "barra", "tools"),
        "Labs.smart_quotes" to listOf("comillas", "quotes"),
        "Labs.swipe_delete_letters" to listOf("borrar", "delete", "retroceso", "deslizar"),
        "Labs.lenient_swipe" to listOf("deslizar", "swipe", "tolerante"),
        "Labs.delete_words" to listOf("borrar", "delete", "retroceso", "palabras"),
        "Labs.hold_delay" to listOf("retardo", "mantener", "hold"),
        "Labs.custom_height" to listOf("altura", "height", "tamano", "porcentaje"),
        "Labs.cursor_speed" to listOf("cursor", "velocidad", "speed"),
        "Labs.hold_space" to listOf("cursor", "espacio", "trackpad", "dictar"),
        "Labs.emoji_favourites" to listOf("emoji", "emojis", "fijados", "favoritos"),
        "Labs.hungarian_qwerty" to listOf("hungaro", "qwerty", "qwertz"),
        "Labs.arabic_layout" to listOf("arabe", "arabic", "العربية"),
        "Labs.korean_layout" to listOf("coreano", "korean", "한국어", "hangul", "두벌식"),
        "Labs.hardware_keyboard" to listOf("teclado", "bluetooth", "usb", "fisico"),
        "Labs.hardware_shortcut" to listOf("atajo", "teclado fisico", "ctrl", "espacio", "shortcut"),
        "Labs.hardware_shortcut_hold" to listOf("mantener", "atajo", "hablar", "hold"),
        "Labs.marks_take_fix_space" to listOf("puntuacion", "coma", "punto"),
        "Labs.marks_keep_space" to listOf("puntuacion", "espacio", "coma"),
        "Labs.hold_click" to listOf("clic", "vibracion", "mantener"),
        "Labs.slide_ticks" to listOf("tic", "vibracion", "deslizar"),
        "Labs.closing_quote_takes_space" to listOf("comillas", "espacio", "quote"),
        "Labs.swiftkey_layout" to listOf("swiftkey", "distribucion", "layout"),
        "Labs.compact_german" to listOf("aleman", "german", "qwertz"),
        "Labs.incognito" to listOf("privacidad", "incognito", "no guardar"),
        "Labs.learn_words" to listOf("aprender", "palabras", "diccionario"),
        "Labs.remember_emails" to listOf("correo", "email", "recordar", "autocompletar", "nombre", "datos", "name"),
        "Labs.contact_names" to listOf("contactos", "nombres", "contact"),
        "Labs.learn_phrases" to listOf("frases", "aprender", "phrases"),
        "Labs.learn_phrases_reset" to listOf("frases", "borrar", "reset"),
        "Labs.blocked_words_clear" to listOf("bloqueadas", "bloquear", "sugerencias", "blocked", "desbloquear"),
        "Privacy.backup_export" to listOf("copia", "backup", "exportar", "restaurar", "reinstalar"),
        "Privacy.backup_import" to listOf("copia", "backup", "importar", "restaurar", "reinstalar"),
        "Labs.bilingual_english" to listOf("ingles", "bilingue", "english"),
        "Labs.bilingual_swipe" to listOf("ingles", "bilingue", "deslizar"),
        "Labs.spanish_neural_lm" to listOf("prediccion", "neuronal", "modelo", "ia"),
        "Labs.retroactive_repair" to listOf("corregir", "palabra anterior", "retroactivo"),
        "Labs.spanish_opening_marks" to listOf("tildes", "acentos", "enie", "ñ", "signos", "interrogacion", "exclamacion"),
        "Labs.fast_taps" to listOf("pulsaciones", "taps", "rapido"),
        "Labs.letter_spaces" to listOf("espacio", "letras", "barra"),
        "Labs.shifted_words" to listOf("desviada", "tecla", "shift"),
        "Labs.search_autocorrect" to listOf("buscador", "barra de busqueda", "url"),
        "Labs.adaptive_touch" to listOf("tacto", "adaptativo", "toque"),
        "Labs.adaptive_touch_reset" to listOf("tacto", "borrar", "reset"),
        "Labs.clipboard_history" to listOf("portapapeles", "clipboard", "copiar", "pegar"),
        "Labs.clipboard_keys" to listOf("portapapeles", "clipboard", "copiar", "pegar", "iconos"),
        "Labs.offer_copied" to listOf("portapapeles", "copiar", "otp", "enlace"),
        "Labs.password_manager_suggestions" to listOf("contrasena", "password", "autofill", "claves"),
        "Labs.voice_only_mode" to listOf("voz", "dictado", "microfono", "voice"),
        "Labs.voice_bar_from_menu" to listOf("voz", "barra", "menu"),
        "Labs.voice_bar_first" to listOf("voz", "barra", "abrir"),
        "Labs.hex_key_left" to listOf("tecla hex", "izquierda", "hex"),
        "Labs.split_unfolded" to listOf("dividido", "plegable", "tableta", "teclado", "split"),
        "Labs.volume_in_menu" to listOf("volumen", "menu", "sonido"),
        "Labs.recent_languages_first" to listOf("idiomas", "recientes", "language"),
        "Labs.key_colors" to listOf("color", "tema", "teclas"),
        "Labs.key_color" to listOf("color", "tema", "teclas"),
        "Labs.silent_keys" to listOf("silencio", "silenciosas", "sin sonido", "clic", "teclas"),
        "Labs.key_click_volume" to listOf("sonido", "clic", "volumen"),
        "Labs.key_vibration" to listOf("vibracion", "haptics", "fuerza"),
        "Labs.imported_words" to listOf("importar", "swiftkey", "palabras"),
        "Labs.imported_words_import" to listOf("importar", "swiftkey", "palabras"),
        "Labs.imported_words_remove" to listOf("borrar", "importadas", "palabras"),
        "Labs.test_keyboard_on_home" to listOf("probar", "inicio", "home"),
        "Labs.usage_study" to listOf("uso", "estadisticas", "privacidad", "local", "feedback"),
        "Labs.usage_examples" to listOf("ejemplos", "palabras", "privacidad", "correcciones"),
        "Labs.usage_paths" to listOf("swipe", "trazos", "depurar", "deslizar"),
        "WordsFile.words_include_learned" to listOf("exportar", "aprendidas", "palabras"),
    )

    private fun entry(
        id: String,
        page: Page,
        title: Int,
        summary: Int? = null,
        kind: SettingKind = SettingKind.Toggle,
        section: Int? = null,
        requires: Int? = null,
    ) = SettingsEntry(
        id = id, page = page, section = section, title = title, summary = summary, kind = kind,
        keywords = keywords[id].orEmpty(), requires = requires,
    )

    @Volatile private var cachedIndex: SettingsSearchIndex? = null

    val entries: List<SettingsEntry> = listOf(
        entry("Dictation.words_file", Page.Dictation, R.string.words_file, R.string.words_file_detail, kind = SettingKind.Choice),
        entry("Dictation.dictation_format_lists", Page.Dictation, R.string.dictation_format_lists, R.string.dictation_format_lists_detail),
        entry("Dictation.settings_style", Page.Dictation, R.string.settings_style, kind = SettingKind.Choice),
        entry("Dictation.settings_dictation_language", Page.Dictation, R.string.settings_dictation_language, kind = SettingKind.Choice),
        entry("Dictation.settings_clean", Page.Dictation, R.string.settings_clean, R.string.settings_clean_detail),
        entry("Dictation.dictation_lowercase", Page.Dictation, R.string.dictation_lowercase, R.string.dictation_lowercase_detail),
        entry("Dictation.dictation_spoken_punctuation", Page.Dictation, R.string.dictation_spoken_punctuation, R.string.dictation_spoken_punctuation_detail),
        entry("Dictation.dictation_sound", Page.Dictation, R.string.dictation_sound, kind = SettingKind.Choice, requires = R.string.dictation_sounds),
        entry("Dictation.dictation_sounds", Page.Dictation, R.string.dictation_sounds, R.string.dictation_sounds_detail),
        entry("Dictation.model_title", Page.Dictation, R.string.model_title, kind = SettingKind.Action),
        entry("Dictation.words_replacements", Page.Dictation, R.string.words_replacements, kind = SettingKind.Choice),
        entry("Dictation.dictation_end_with_period", Page.Dictation, R.string.dictation_end_with_period, R.string.dictation_end_with_period_detail),
        entry("Dictation.settings_translate", Page.Dictation, R.string.settings_translate, R.string.settings_translate_needs_spanish),
        entry("Dictation.dictation_vocabulary", Page.Dictation, R.string.dictation_vocabulary, R.string.dictation_vocabulary_detail),
        entry("Keyboard.settings_keyboard_height", Page.Keyboard, R.string.settings_keyboard_height, kind = SettingKind.Choice),
        entry("Keyboard.settings_autocorrect", Page.Keyboard, R.string.settings_autocorrect, R.string.settings_autocorrect_detail),
        entry("Keyboard.settings_spatial", Page.Keyboard, R.string.settings_spatial, R.string.settings_spatial_detail, requires = R.string.settings_autocorrect),
        entry("Keyboard.settings_keyboard_layout", Page.Keyboard, R.string.settings_keyboard_layout, kind = SettingKind.Choice),
        entry("Keyboard.settings_swipe", Page.Keyboard, R.string.settings_swipe, R.string.settings_swipe_detail),
        entry("Keyboard.settings_swear_words", Page.Keyboard, R.string.settings_swear_words, R.string.settings_swear_words_detail),
        entry("Keyboard.settings_haptics", Page.Keyboard, R.string.settings_haptics, R.string.settings_haptics_detail),
        entry("Keyboard.settings_popups", Page.Keyboard, R.string.settings_popups, R.string.settings_popups_detail),
        entry("Keyboard.settings_auto_capitalisation", Page.Keyboard, R.string.settings_auto_capitalisation, R.string.settings_auto_capitalisation_detail),
        entry("WordsFile.words_include_learned", Page.WordsFile, R.string.words_include_learned, R.string.words_include_learned_detail),
        entry("MyWords.my_words", Page.MyWords, R.string.my_words, R.string.my_words_detail, kind = SettingKind.Action),
        entry("MyWords.personal_dictionary", Page.MyWords, R.string.settings_personal_dictionary, R.string.settings_personal_dictionary_detail, kind = SettingKind.Action),
        entry("Labs.learn_fixes", Page.Labs, R.string.learn_fixes, R.string.learn_fixes_detail, section = R.string.labs_dictation),
        entry("Labs.field_words", Page.Labs, R.string.field_words, R.string.field_words_detail, section = R.string.labs_dictation),
        entry("Labs.fast_english", Page.Labs, R.string.fast_english, R.string.fast_english_detail, section = R.string.labs_dictation),
        entry("Labs.tiny_asr_spanish", Page.Labs, R.string.tiny_asr_spanish, R.string.tiny_asr_spanish_detail, section = R.string.labs_dictation),
        entry("Labs.quick_dictation", Page.Labs, R.string.quick_dictation, R.string.quick_dictation_detail, section = R.string.labs_dictation),
        entry("Labs.pick_model", Page.Labs, R.string.pick_model, R.string.pick_model_detail, section = R.string.labs_dictation),
        entry("Labs.learn_fixes_delete", Page.Labs, R.string.learn_fixes_delete, kind = SettingKind.Choice, section = R.string.labs_dictation, requires = R.string.learn_fixes),
        entry("Labs.listen_for_language", Page.Labs, R.string.listen_for_language, R.string.listen_for_language_detail, section = R.string.labs_dictation),
        entry("Labs.speech_recognizer", Page.Labs, R.string.speech_recognizer, R.string.speech_recognizer_detail, section = R.string.labs_dictation),
        entry("Labs.auto_stop_dictation", Page.Labs, R.string.auto_stop_dictation, R.string.auto_stop_dictation_detail, section = R.string.labs_dictation),
        entry("Labs.signature", Page.Labs, R.string.signature, R.string.signature_detail, section = R.string.labs_output),
        entry("Labs.voice_bar_first", Page.Labs, R.string.voice_bar_first, R.string.voice_bar_first_detail, section = R.string.labs_keyboard, requires = R.string.voice_bar_from_menu),
        entry("Labs.spanish_opening_marks", Page.Labs, R.string.spanish_opening_marks, R.string.spanish_opening_marks_detail, section = R.string.labs_keyboard),
        entry("Labs.learn_words", Page.Labs, R.string.learn_words, R.string.learn_words_detail, section = R.string.labs_keyboard),
        entry("Labs.remember_emails", Page.Labs, R.string.remember_emails, R.string.remember_emails_detail, section = R.string.labs_keyboard),
        entry("Labs.learn_phrases", Page.Labs, R.string.learn_phrases, R.string.learn_phrases_detail, section = R.string.labs_keyboard),
        entry("Labs.search_autocorrect", Page.Labs, R.string.search_autocorrect, R.string.search_autocorrect_detail, section = R.string.labs_keyboard),
        entry("Labs.voice_bar_from_menu", Page.Labs, R.string.voice_bar_from_menu, R.string.voice_bar_from_menu_detail, section = R.string.labs_keyboard),
        entry("Labs.swipe_delete_letters", Page.Labs, R.string.swipe_delete_letters, R.string.swipe_delete_letters_detail, section = R.string.labs_keyboard),
        entry("Labs.delete_words", Page.Labs, R.string.delete_words, R.string.delete_words_detail, section = R.string.labs_keyboard),
        entry("Labs.emoji_search", Page.Labs, R.string.emoji_search, R.string.emoji_search_detail, section = R.string.labs_keyboard),
        entry("Labs.hold_click", Page.Labs, R.string.hold_click, R.string.hold_click_detail, section = R.string.labs_keyboard),
        entry("Labs.key_color", Page.Labs, R.string.key_color, kind = SettingKind.Choice, section = R.string.labs_keyboard, requires = R.string.key_colors),
        entry("Labs.key_colors", Page.Labs, R.string.key_colors, section = R.string.labs_keyboard),
        entry("Labs.smart_quotes", Page.Labs, R.string.smart_quotes, R.string.smart_quotes_detail, section = R.string.labs_keyboard),
        entry("Labs.retroactive_repair", Page.Labs, R.string.retroactive_repair, R.string.retroactive_repair_detail, section = R.string.labs_keyboard),
        entry("Labs.lenient_swipe", Page.Labs, R.string.lenient_swipe, R.string.lenient_swipe_detail, section = R.string.labs_keyboard),
        entry("Labs.bilingual_swipe", Page.Labs, R.string.bilingual_swipe, R.string.bilingual_swipe_detail, section = R.string.labs_keyboard, requires = R.string.bilingual_english),
        entry("Labs.compact_german", Page.Labs, R.string.compact_german, R.string.compact_german_detail, section = R.string.labs_keyboard),
        entry("Labs.swiftkey_layout", Page.Labs, R.string.swiftkey_layout, R.string.swiftkey_layout_detail, section = R.string.labs_keyboard),
        entry("Labs.emoji_kitchen", Page.Labs, R.string.emoji_kitchen, R.string.emoji_kitchen_detail, section = R.string.labs_keyboard),
        entry("Labs.marks_keep_space", Page.Labs, R.string.marks_keep_space, R.string.marks_keep_space_detail, section = R.string.labs_keyboard),
        entry("Labs.number_row", Page.Labs, R.string.number_row, R.string.number_row_detail, section = R.string.labs_keyboard),
        entry("Labs.keyboard_tools", Page.Labs, R.string.keyboard_tools, R.string.keyboard_tools_detail, section = R.string.labs_keyboard),
        entry("Labs.tools_between_words", Page.Labs, R.string.tools_between_words, R.string.tools_between_words_detail, section = R.string.labs_keyboard, requires = R.string.keyboard_tools),
        entry("Labs.clipboard_history", Page.Labs, R.string.clipboard_history, R.string.clipboard_history_detail, section = R.string.labs_keyboard),
        entry("Labs.clipboard_keys", Page.Labs, R.string.clipboard_keys, R.string.clipboard_keys_detail, section = R.string.labs_keyboard),
        entry("Labs.recent_languages_first", Page.Labs, R.string.recent_languages_first, R.string.recent_languages_first_detail, section = R.string.labs_keyboard),
        entry("Labs.imported_words_import", Page.Labs, R.string.imported_words_import, kind = SettingKind.Action, section = R.string.labs_keyboard, requires = R.string.imported_words),
        entry("Labs.incognito", Page.Labs, R.string.incognito, R.string.incognito_detail, section = R.string.labs_keyboard),
        entry("Labs.bilingual_english", Page.Labs, R.string.bilingual_english, R.string.bilingual_english_detail, section = R.string.labs_keyboard),
        entry("Labs.key_vibration", Page.Labs, R.string.key_vibration, R.string.key_vibration_detail, section = R.string.labs_keyboard),
        entry("Labs.closing_quote_takes_space", Page.Labs, R.string.closing_quote_takes_space, R.string.closing_quote_takes_space_detail, section = R.string.labs_keyboard),
        entry("Labs.letter_spaces", Page.Labs, R.string.letter_spaces, R.string.letter_spaces_detail, section = R.string.labs_keyboard),
        entry("Labs.hold_space", Page.Labs, R.string.hold_space, R.string.hold_space_detail, kind = SettingKind.Choice, section = R.string.labs_keyboard),
        entry("Labs.emoji_favourites", Page.Labs, R.string.emoji_favourites, R.string.emoji_favourites_detail, section = R.string.labs_keyboard),
        entry("Labs.hungarian_qwerty", Page.Labs, R.string.hungarian_qwerty, R.string.hungarian_qwerty_detail, section = R.string.labs_keyboard),
        entry("Labs.arabic_layout", Page.Labs, R.string.arabic_layout, R.string.arabic_layout_detail, section = R.string.labs_keyboard),
        entry("Labs.korean_layout", Page.Labs, R.string.korean_layout, R.string.korean_layout_detail, section = R.string.labs_keyboard),
        entry("Labs.hardware_keyboard", Page.Labs, R.string.hardware_keyboard, R.string.hardware_keyboard_detail, section = R.string.labs_keyboard),
        entry("Labs.hardware_shortcut", Page.Labs, R.string.hardware_shortcut, R.string.hardware_shortcut_detail, kind = SettingKind.Choice, section = R.string.labs_keyboard, requires = R.string.hardware_keyboard),
        entry("Labs.hardware_shortcut_hold", Page.Labs, R.string.hardware_shortcut_hold, R.string.hardware_shortcut_hold_detail, section = R.string.labs_keyboard, requires = R.string.hardware_keyboard),
        entry("Labs.voice_only_mode", Page.Labs, R.string.voice_only_mode, R.string.voice_only_detail, section = R.string.labs_keyboard),
        entry("Labs.local_currency", Page.Labs, R.string.local_currency, R.string.local_currency_detail, section = R.string.labs_keyboard),
        entry("Labs.contact_names", Page.Labs, R.string.contact_names, R.string.contact_names_detail, section = R.string.labs_keyboard),
        entry("Labs.offer_copied", Page.Labs, R.string.offer_copied, R.string.offer_copied_detail, section = R.string.labs_keyboard),
        entry("Labs.shifted_words", Page.Labs, R.string.shifted_words, R.string.shifted_words_detail, section = R.string.labs_keyboard),
        entry("Labs.imported_words", Page.Labs, R.string.imported_words, R.string.imported_words_detail, section = R.string.labs_keyboard),
        entry("Labs.spanish_neural_lm", Page.Labs, R.string.spanish_neural_lm, R.string.spanish_neural_lm_detail, section = R.string.labs_keyboard),
        entry("Labs.test_keyboard_on_home", Page.Labs, R.string.test_keyboard_on_home, R.string.test_keyboard_on_home_detail, section = R.string.labs_keyboard),
        entry("Labs.fast_taps", Page.Labs, R.string.fast_taps, R.string.fast_taps_detail, section = R.string.labs_keyboard),
        entry("Labs.marks_take_fix_space", Page.Labs, R.string.marks_take_fix_space, R.string.marks_take_fix_space_detail, section = R.string.labs_keyboard),
        entry("Labs.imported_words_remove", Page.Labs, R.string.imported_words_remove, kind = SettingKind.Action, section = R.string.labs_keyboard, requires = R.string.imported_words),
        entry("Labs.speech_requests", Page.Labs, R.string.speech_requests, R.string.speech_requests_detail, section = R.string.labs_keyboard),
        entry("Labs.adaptive_touch_reset", Page.Labs, R.string.adaptive_touch_reset, kind = SettingKind.Choice, section = R.string.labs_keyboard, requires = R.string.adaptive_touch),
        entry("Labs.learn_phrases_reset", Page.Labs, R.string.learn_phrases_reset, kind = SettingKind.Choice, section = R.string.labs_keyboard, requires = R.string.learn_phrases),
        entry("Labs.blocked_words_clear", Page.Labs, R.string.blocked_words_clear, kind = SettingKind.Action, section = R.string.labs_keyboard),
        entry("Labs.hold_delay", Page.Labs, R.string.hold_delay, R.string.hold_delay_detail, kind = SettingKind.Choice, section = R.string.labs_keyboard),
        entry("Labs.custom_height", Page.Labs, R.string.custom_height, R.string.custom_height_detail, section = R.string.labs_keyboard),
        entry("Labs.emoji_suggestions", Page.Labs, R.string.emoji_suggestions, R.string.emoji_suggestions_detail, section = R.string.labs_keyboard),
        entry("Labs.password_manager_suggestions", Page.Labs, R.string.password_manager_suggestions, R.string.password_manager_suggestions_detail, section = R.string.labs_keyboard),
        entry("Labs.letter_symbols", Page.Labs, R.string.letter_symbols, R.string.letter_symbols_detail, section = R.string.labs_keyboard),
        entry("Labs.adaptive_touch", Page.Labs, R.string.adaptive_touch, R.string.adaptive_touch_detail, section = R.string.labs_keyboard),
        entry("Labs.hex_key_left", Page.Labs, R.string.hex_key_left, R.string.hex_key_left_detail, section = R.string.labs_keyboard),
        entry("Labs.split_unfolded", Page.Labs, R.string.split_unfolded, R.string.split_unfolded_detail, section = R.string.labs_keyboard),
        entry("Labs.slide_ticks", Page.Labs, R.string.slide_ticks, R.string.slide_ticks_detail, section = R.string.labs_keyboard),
        entry("Labs.cursor_speed", Page.Labs, R.string.cursor_speed, R.string.cursor_speed_detail, kind = SettingKind.Choice, section = R.string.labs_keyboard),
        entry("Labs.silent_keys", Page.Labs, R.string.silent_keys, R.string.silent_keys_detail, section = R.string.labs_keyboard),
        entry("Labs.key_click_volume", Page.Labs, R.string.key_click_volume, R.string.key_click_volume_detail, section = R.string.labs_keyboard),
        entry("Labs.volume_in_menu", Page.Labs, R.string.volume_in_menu, R.string.volume_in_menu_detail, section = R.string.labs_keyboard),
        entry("Labs.usage_study", Page.Labs, R.string.usage_study, R.string.usage_study_detail, section = R.string.labs_privacy),
        entry("Labs.usage_examples", Page.Labs, R.string.usage_examples, R.string.usage_examples_detail, section = R.string.labs_privacy, requires = R.string.usage_study),
        entry("Labs.usage_paths", Page.Labs, R.string.usage_paths, R.string.usage_paths_detail, section = R.string.labs_privacy, requires = R.string.usage_examples),
        entry("Privacy.backup_export", Page.Privacy, R.string.backup_export, R.string.backup_detail, kind = SettingKind.Action),
        entry("Privacy.backup_import", Page.Privacy, R.string.backup_import, R.string.backup_detail, kind = SettingKind.Action),
    )

    /** Everything the search reads, resolved and normalized once per app language. The strings stay on the
     * entry, so the keyboard's key press only compares them. */
    @Synchronized fun index(context: Context): SettingsSearchIndex {
        val locales = context.resources.configuration.locales
        cachedIndex?.takeIf { it.locales == locales }?.let { return it }
        val rows = entries.map { entry ->
            val title = context.getString(entry.title)
            val summary = entry.summary?.let { context.getString(it) }
            val section = entry.section?.let { context.getString(it) }.orEmpty()
            val page = context.getString(entry.page.title)
            val path = if (section.isEmpty()) page else "$page › $section"
            SettingsSearchRow(
                entry = entry, title = title, summary = summary, path = path,
                normalizedTitle = normalize(title), normalizedSummary = normalize(summary.orEmpty()),
                normalizedSection = normalize(section), normalizedPath = normalize(page),
                normalizedWords = entry.keywords.joinToString(" ") { normalize(it) },
            )
        }
        return SettingsSearchIndex(locales, rows).also { cachedIndex = it }
    }

    /** Accent- and case-insensitive, token by token; exact titles first. Empty when the query is blank. */
    fun search(context: Context, query: String): List<SettingsSearchHit> =
        searchRows(index(context).rows, query)

    /** The pure matching and ranking, over rows whose text is already normalized. */
    internal fun searchRows(rows: List<SettingsSearchRow>, query: String): List<SettingsSearchHit> {
        val q = normalize(query)
        if (q.isEmpty()) return emptyList()
        val tokens = q.split(' ').filter { it.isNotEmpty() }
        return rows.asSequence().mapNotNull { row ->
            if (!tokens.all { row.haystack.contains(it) }) return@mapNotNull null
            val rank = when {
                row.normalizedTitle == q -> 0
                row.normalizedTitle.startsWith(q) -> 1
                row.normalizedTitle.contains(q) -> 2
                row.normalizedSummary.contains(q) || row.normalizedWords.contains(q) -> 3
                row.normalizedPath.contains(q) || row.normalizedSection.contains(q) -> 4
                else -> 5
            }
            row to rank
        }.sortedWith(compareBy({ it.second }, { it.first.entry.page.ordinal }, { it.first.title }))
            .map { SettingsSearchHit(it.first.entry, it.first.title, it.first.summary, it.first.path) }
            .toList()
    }

    /** The visible parent a hidden search result points at, such as Inglés bilingüe for its swipe switch. */
    fun parentOf(entry: SettingsEntry): SettingsEntry? {
        val title = entry.requires ?: return null
        return entries.firstOrNull { it.title == title && it.page == entry.page }
            ?: entries.firstOrNull { it.title == title }
    }

    internal fun normalize(text: String): String {
        val folded = buildString {
            for (c in Normalizer.normalize(text, Normalizer.Form.NFD)) {
                if (Character.getType(c) != Character.NON_SPACING_MARK.toInt()) append(c)
            }
        }
        return folded.lowercase(Locale.ROOT).split(" ", "\t", "\n", "\r")
            .filter { it.isNotEmpty() }.joinToString(" ")
    }
}
