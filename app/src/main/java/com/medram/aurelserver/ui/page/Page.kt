package com.medram.aurelserver.ui.page

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import com.medram.aurelserver.ui.design.PillStyle

/**
 * What a service screen shows, as data. A screen builds a [Page] of [Block]s from what its service answered and
 * [PageUi] draws it with the pieces of the Downloads screen, so every screen looks the same and none of them
 * builds views by hand. Labels are English; the renderer translates them (data such as titles is shown as given).
 */
class Page(
    val blocks: List<Block>,
    /** Card above the list (stays when the list scrolls). */
    val summary: Block.Summary? = null,
    /** Search field, icon buttons and filters; they slide away while the list scrolls down. */
    val toolbar: Toolbar? = null,
    /** Title of the back bar shown above a detail or secondary page. */
    val back: String? = null,
    /** The list starts at the top again when this changes. */
    val scrollKey: Any? = null,
)

class Toolbar(
    val hint: String,
    val query: String,
    val onQuery: (String) -> Unit,
    val icons: List<IconAct> = emptyList(),
    val filters: List<String> = emptyList(),
    val filter: Int = 0,
    val onFilter: (Int) -> Unit = {},
    val onSubmit: (() -> Unit)? = null,
    /** false: the search field is the screen's main control and always shows; true: a search button opens it. */
    val collapsible: Boolean = true,
)

/** A pill button. [key] names it for the busy spinner while its job runs ([PageScreen.action]). */
class Act(
    val label: String,
    val style: PillStyle = PillStyle.TONAL,
    val icon: Int = 0,
    val key: String? = null,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

class IconAct(val icon: Int, val label: String, val selected: Boolean = false, val onClick: () -> Unit)

/** A coloured status label; [color] is an ARGB int from AppTheme. */
class Tag(val text: String, val color: Int)

/** An image loaded off the UI thread through the poster cache; [load] gets the wanted height in pixels. */
class Poster(val key: String?, val load: (Int) -> Bitmap?)

class Cell(val title: String, val sub: String, val poster: Poster?, val tag: Tag?, val onClick: () -> Unit)

sealed class Block {
    class Summary(val icon: Int, val value: String, val second: String?, val caption: String) : Block()

    /** Small section heading. */
    class Label(val text: String, val accent: Boolean = false, val action: Act? = null) : Block()

    /** A list entry: its own card at the top level, a row inside a [Panel] or a sheet. */
    class Item(
        val title: String,
        val subtitle: String? = null,
        val meta: String? = null,
        val tag: Tag? = null,
        val poster: Poster? = null,
        val posterW: Int = 44,
        val icon: Int = 0,
        val progress: Float? = null,
        val progressColor: Int? = null,
        val note: String? = null,
        val noteColor: Int? = null,
        val acts: List<Act> = emptyList(),
        val trailing: IconAct? = null,
        val titleLines: Int = 2,
        val onClick: (() -> Unit)? = null,
        val key: Any? = null,
    ) : Block()

    class Grid(val cells: List<Cell>, val columns: Int = 3) : Block()

    /** A card holding rows (key/value lines, text, buttons, switches, items). */
    class Panel(val title: String?, val rows: List<Block>, val action: Act? = null) : Block()

    class KV(val label: String, val value: String, val mono: Boolean = false) : Block()

    /** [raw]: text from outside (a title, a description, a path), shown as it is. */
    class Body(val text: String, val color: Int? = null, val maxLines: Int = Int.MAX_VALUE, val mono: Boolean = false,
               val small: Boolean = false, val raw: Boolean = mono) : Block()

    class Buttons(val acts: List<Act>) : Block()

    class Toggle(val title: String, val note: String?, val state: MutableState<Boolean>, val enabled: Boolean = true,
                 val onChange: ((Boolean) -> Unit)? = null) : Block()

    class Meter(val fraction: Float, val color: Int, val title: String? = null, val caption: String? = null) : Block()

    class Pager(val page: Int, val total: Int, val size: Int, val onPage: (Int) -> Unit) : Block()

    class Empty(val title: String, val text: String? = null, val icon: Int = 0, val act: Act? = null) : Block()

    class Failure(val title: String, val text: String?, val acts: List<Act>) : Block()

    class Loading(val text: String) : Block()

    class Field(val label: String, val state: MutableState<String>, val hint: String = "", val mono: Boolean = false,
                val number: Boolean = false, val password: Boolean = false, val lines: Int = 1, val error: String? = null) : Block()

    /** A field that opens a list of [options]. */
    class Choice(val label: String, val options: List<String>, val selected: MutableState<Int>, val onPick: ((Int) -> Unit)? = null) : Block()

    class Segments(val labels: List<String>, val selected: Int, val onSelect: (Int) -> Unit) : Block()

    /** Poster, title, caption, tags and an overview that expands on tap: the top of a detail page. */
    class Hero(val poster: Poster?, val title: String, val caption: String, val tags: List<Tag>, val text: String?) : Block()

    /** A sheet row with a round icon ("More" menu, choices). */
    class Option(val icon: Int, val title: String, val note: String? = null, val danger: Boolean = false,
                 val selected: Boolean = false, val onClick: () -> Unit) : Block()

    class Custom(val content: @Composable () -> Unit) : Block()
}
