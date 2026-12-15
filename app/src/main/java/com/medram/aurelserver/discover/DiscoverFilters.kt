package com.medram.aurelserver.discover

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class Sort { DEFAULT, RATING, YEAR }

/** Filter and order for the lists in Discover. [decade] is the first year of the decade (0 = any), [genre] empty = any. */
data class Filters(
    val sort: Sort = Sort.DEFAULT,
    val minRating: Double = 0.0,
    val decade: Int = 0,
    val genre: String = "",
) {
    val active: Boolean get() = this != Filters()

    fun apply(list: List<Title>): List<Title> {
        val kept = list.filter { t ->
            (minRating <= 0.0 || (t.rating.toDoubleOrNull() ?: 0.0) >= minRating) &&
                (decade == 0 || yearOf(t).let { it in decade..decade + 9 }) &&
                (genre.isEmpty() || t.genres.any { it.equals(genre, true) })
        }
        return when (sort) {
            Sort.DEFAULT -> kept
            Sort.RATING -> kept.sortedByDescending { it.rating.toDoubleOrNull() ?: 0.0 }
            Sort.YEAR -> kept.sortedByDescending { yearOf(it) }
        }
    }

    companion object {
        /** The first year in "2019", "2019-2021" or "2019–" (0 when there is none). */
        fun yearOf(t: Title): Int = Regex("\\d{4}").find(t.year)?.value?.toInt() ?: 0

        /** The newest search first, no repeats (ignoring case), at most [max]. */
        fun pushHistory(old: List<String>, query: String, max: Int = 8): List<String> {
            val q = query.trim()
            if (q.isEmpty()) return old
            return (listOf(q) + old.filterNot { it.equals(q, true) }).take(max)
        }
    }
}

/** Search history and the watch-later list, kept on the phone. */
object DiscoverStore {
    private fun sp(c: Context) = c.getSharedPreferences("jellyarr_discover", Context.MODE_PRIVATE)

    fun history(c: Context): List<String> =
        (sp(c).getString("history", "") ?: "").split('\n').filter { it.isNotBlank() }

    fun pushHistory(c: Context, q: String): List<String> {
        val h = Filters.pushHistory(history(c), q)
        sp(c).edit().putString("history", h.joinToString("\n")).apply()
        return h
    }

    fun clearHistory(c: Context) { sp(c).edit().remove("history").apply() }

    fun saved(c: Context): List<Title> = try {
        val arr = JSONArray(sp(c).getString("watch_later", "[]"))
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val g = o.optJSONArray("genres")
            Title(
                imdb = o.optString("id"), type = o.optString("type"), name = o.optString("name"),
                poster = o.optString("poster").ifEmpty { null }, background = o.optString("background").ifEmpty { null },
                year = o.optString("year"), rating = o.optString("rating"),
                genres = g?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList(),
                description = o.optString("description"),
            )
        }.filter { it.imdb.startsWith("tt") }
    } catch (_: Throwable) { emptyList() }

    /** Adds the title to the list, or removes it when it is already there. Returns the new list (newest first). */
    fun toggleSaved(c: Context, t: Title): List<Title> {
        val now = saved(c)
        val next = if (now.any { it.imdb == t.imdb }) now.filterNot { it.imdb == t.imdb } else listOf(t) + now
        val arr = JSONArray()
        next.forEach {
            arr.put(JSONObject().put("id", it.imdb).put("type", it.type).put("name", it.name).put("poster", it.poster ?: "")
                .put("background", it.background ?: "").put("year", it.year).put("rating", it.rating)
                .put("genres", JSONArray(it.genres)).put("description", it.description))
        }
        sp(c).edit().putString("watch_later", arr.toString()).apply()
        return next
    }

    /** A Trakt list the user turned on as a row: [user] is "me" for their own lists. */
    data class ListRef(val user: String, val slug: String, val name: String) {
        val key: String get() = "$user/$slug"
    }

    fun traktLists(c: Context): List<ListRef> = try {
        val a = JSONArray(sp(c).getString("trakt_lists", "[]"))
        (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { ListRef(it.optString("user"), it.optString("slug"), it.optString("name")) } }
            .filter { it.user.isNotEmpty() && it.slug.isNotEmpty() }
    } catch (_: Throwable) { emptyList() }

    fun toggleTraktList(c: Context, l: ListRef): List<ListRef> {
        val now = traktLists(c)
        val next = if (now.any { it.key == l.key }) now.filterNot { it.key == l.key } else now + l
        val a = JSONArray()
        next.forEach { a.put(JSONObject().put("user", it.user).put("slug", it.slug).put("name", it.name)) }
        sp(c).edit().putString("trakt_lists", a.toString()).apply()
        return next
    }
}
