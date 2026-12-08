package com.jellyarr.app.services;

import static org.junit.Assert.*;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class TraktTest {

    @Test public void movieAndShowKeys() throws Exception {
        assertEquals(Arrays.asList("m:imdb:tt1", "m:tmdb:2"), TraktSync.movieKeys(new JSONObject("{\"Imdb\":\"tt1\",\"Tmdb\":\"2\"}")));
        assertEquals(Arrays.asList("imdb:tt9", "tvdb:5"), TraktSync.showKeys(new JSONObject("{\"imdb\":\"tt9\",\"tvdb\":5,\"tmdb\":0}")));
        assertTrue(TraktSync.movieKeys(new JSONObject("{\"imdb\":null,\"tmdb\":null}")).isEmpty());
        assertEquals("e:tvdb:5:1:3", TraktSync.episodeKey("tvdb:5", 1, 3));
    }

    @Test public void watchedLists() throws Exception {
        JSONArray movies = new JSONArray("[{\"movie\":{\"ids\":{\"imdb\":\"tt1\",\"tmdb\":2}}}]");
        assertEquals(new HashSet<>(Arrays.asList("m:imdb:tt1", "m:tmdb:2")), TraktSync.watchedMovieKeys(movies));
        JSONArray shows = new JSONArray("[{\"show\":{\"ids\":{\"tvdb\":7,\"imdb\":\"tt7\"}},\"seasons\":[{\"number\":2,\"episodes\":[{\"number\":4}]}]}]");
        Set<String> s = TraktSync.watchedEpisodeKeys(shows);
        assertTrue(s.contains("e:tvdb:7:2:4"));
        assertTrue(s.contains("e:imdb:tt7:2:4"));
        assertEquals(2, s.size());
    }

    @Test public void dates() {
        assertEquals("2026-12-06T16:48:20.000Z", TraktSync.traktDate("2026-12-06T16:48:20.1234567Z"));
        assertEquals("1970-01-01T00:00:00Z", TraktSync.iso(0));
        assertTrue(TraktSync.traktDate(null).endsWith(".000Z"));
    }

    @Test public void parseItems() throws Exception {
        JSONArray a = new JSONArray("[{\"movie\":{\"title\":\"A\",\"year\":2020,\"rating\":7.46,\"language\":\"en\",\"genres\":[\"Action\"],\"ids\":{\"tmdb\":11,\"imdb\":\"tt11\"}}},"
                + "{\"title\":\"B\",\"year\":2019,\"ids\":{\"tvdb\":22}},{\"show\":{\"title\":\"no ids\",\"ids\":{}}}]");
        List<TraktLists.Item> items = TraktLists.parseAll(a, "show");
        assertEquals(2, items.size());
        assertEquals("movie", items.get(0).type);
        assertEquals(75, items.get(0).rating);
        assertEquals("m:tmdb:11", items.get(0).key());
        assertEquals("s:tvdb:22", items.get(1).key());
        assertEquals("B (2019)", items.get(1).label());
    }

    @Test public void listUrl() {
        assertArrayEquals(new String[]{"someone", "my-list"}, TraktLists.parseListUrl("https://trakt.tv/users/someone/lists/my-list?sort=rank"));
        assertNull(TraktLists.parseListUrl("https://example.com/x"));
        assertNull(TraktLists.parseListUrl(null));
    }

    @Test public void filters() throws Exception {
        TraktLists.Item it = TraktLists.parse(new JSONObject("{\"movie\":{\"title\":\"A\",\"year\":2010,\"rating\":6.0,\"language\":\"fr\",\"genres\":[\"horror\",\"drama\"],\"ids\":{\"tmdb\":3}}}"), null);
        JSONObject l = TraktLists.newList();
        assertNull(TraktLists.filteredOut(l, it, Collections.emptySet()));
        assertNotNull(TraktLists.filteredOut(new JSONObject(l.toString()).put("year_from", 2015), it, null));
        assertNotNull(TraktLists.filteredOut(new JSONObject(l.toString()).put("year_to", 2005), it, null));
        assertNotNull(TraktLists.filteredOut(new JSONObject(l.toString()).put("min_rating", 70), it, null));
        assertNull(TraktLists.filteredOut(new JSONObject(l.toString()).put("min_rating", 60), it, null));
        assertNotNull(TraktLists.filteredOut(new JSONObject(l.toString()).put("genres_in", "comedy, action"), it, null));
        assertNull(TraktLists.filteredOut(new JSONObject(l.toString()).put("genres_in", "Drama"), it, null));
        assertNotNull(TraktLists.filteredOut(new JSONObject(l.toString()).put("genres_out", "horror"), it, null));
        assertNotNull(TraktLists.filteredOut(new JSONObject(l.toString()).put("languages", "en, ar"), it, null));
        assertNull(TraktLists.filteredOut(new JSONObject(l.toString()).put("languages", "FR"), it, null));
        Set<String> watched = new HashSet<>(Collections.singletonList("m:tmdb:3"));
        assertEquals("already watched", TraktLists.filteredOut(l, it, watched));
        assertNull(TraktLists.filteredOut(new JSONObject(l.toString()).put("skip_watched", false), it, watched));
    }

    @Test public void scrobbleHelpers() throws Exception {
        assertEquals(50.0, TraktScrobble.percent(50, 100), 0.001);
        assertEquals(0.0, TraktScrobble.percent(10, 0), 0.001);
        assertEquals(100.0, TraktScrobble.percent(200, 100), 0.001);
        assertEquals(TraktScrobble.parseDate("2026-12-06T21:00:00Z") + 60_000L, TraktScrobble.parseDate("2026-12-06T21:01:00.1234567Z"));
        assertEquals(0L, TraktScrobble.parseDate(null));
        JSONObject ids = TraktSync.traktIds(new JSONObject("{\"Imdb\":\"tt1\",\"Tmdb\":\"2\",\"Tvdb\":\"3\"}"), true);
        assertEquals("tt1", ids.getString("imdb"));
        assertEquals(3L, ids.getLong("tvdb"));
        assertFalse(TraktSync.traktIds(new JSONObject("{\"Tvdb\":\"3\"}"), false).has("tvdb"));
    }
}
