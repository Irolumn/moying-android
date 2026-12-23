package com.moying.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real 2.7 layout inside the suite's isolated preferences. */
internal fun unifiedLibraryRegression(context: Context) {
    fun film(source: String, title: String, year: String, labels: List<String>): JSONObject {
        val line = PlaybackRoute("line:$source", source, labels.mapIndexed { i, label ->
            Episode(i + 1, label, "https://example.invalid/$source/$i.mp4")
        })
        return JSONObject().put("id", "tvbox:$source:91").put("title", title).put("category", "剧集")
            .put("year", year).put("routes", SourceImport.routesJson(listOf(line)))
    }
    val a = film("alpha", "远山", "2024", listOf("第1集","第2集","第3集"))
    val b = film("beta", "远山（高清）", "2024", listOf("EP3","EP2","EP1"))
    val c = film("gamma", "远山", "2014", listOf("EP1","EP2","EP3"))
    val aid = a.getString("id")
    val bid = b.getString("id")
    val cid = c.getString("id")
    fun row(id: String, route: String, episode: Int, at: Long) = JSONObject()
        .put("movieId", id).put("episode", episode).put("routeId", route)
        .put("watchedAt", at).put("position", 20000).put("duration", 90000)
    val old = JSONArray().put(row(bid, "line:beta", 1, 3000)).put(row(aid, "line:alpha", 2, 2000))
        .put(row(cid, "line:gamma", 1, 1000))
    val saved = JSONArray().put(a).put(b).put(c).toString()
    val prefs = context.getSharedPreferences("moying_tvbox_v1", 0)
    prefs.edit().putString("history", old.toString()).putString("watchedMovies", saved)
        .putString("favoriteMovies", saved).putStringSet("series-updates", setOf(bid)).commit()
    context.getSharedPreferences(PROGRESS_STORE, 0).edit().putString("movieId", bid)
        .putLong("base", 3000).putLong("at", 3500).putLong("position", 31400)
        .putString("route", "line:beta").putInt("episode", 1).commit()
    context.getSharedPreferences(EPISODE_STORE, 0).edit()
        .putString("${aid.length}:$aid:line:alpha:1", "7100/90000")
        .putString("${aid.length}:$aid:line:alpha:2", "20000/90000").commit()

    val repo = TvBoxMovieRepository(context)
    check(repo.history.map { it.movieId } == listOf(bid, cid))
    check(repo.favorites.map { it.id } == listOf(aid, cid))
    check(repo.historyFor(aid)?.let { it.episode == 3 && it.routeId == "line:alpha" && it.positionMillis == 31400L } == true)
    check(repo.episodeProgress(bid, "line:beta", 3)?.position == 7100L)
    check(repo.episodeProgress(aid, "line:alpha", 3)?.position == 31400L)
    check(repo.highestEpisodes()[aid] == 3)
    check(repo.historyFor(cid)?.positionMillis == 20000L)
    check(repo.unifiedCollections(LibraryCollectionsSnapshot(mapOf(bid to WatchStatusGroup.WATCHING),
        listOf(CustomCollection("1","家",listOf(bid,aid),0)))).let {
        it.statusByMovie[aid] == WatchStatusGroup.WATCHING && it.collections.single().movieIds == listOf(aid)
    })
    check(prefs.getString("history", "") == old.toString() && prefs.getString("favoriteMovies", "") == saved)
    val snapshot = AppBackupCodec.decode(AppBackupCodec.encode(AppBackupManager.capture(context, repo)))
    val undoFavorite = repo.removeFavoriteWithUndo(repo.getMovie(bid)!!)
    check(!repo.isFavorite(aid) && !repo.isFavorite(bid) && repo.isFavorite(cid))
    undoFavorite()
    check(repo.isFavorite(aid) && repo.isFavorite(bid) && bid in repo.newEpisodes)
    check(JSONArray(prefs.getString("favoriteMovies","")).length() == 3)
    val undo = repo.removeHistoryWithUndo(setOf(aid))
    check(repo.history.single().movieId == cid && repo.historyFor(bid) == null)
    check(repo.journal.read(aid, "line:alpha", 1) == null)
    val newer = WatchHistory(aid, 3, 6000, 90000, 4000, "line:alpha")
    repo.saveHistory(newer)
    undo()
    check(repo.history.first() == newer && repo.history.size == 2)
    check(repo.episodeProgress(bid, "line:beta", 1)?.position == 6000L)
    check(repo.episodeProgress(bid, "line:beta", 3)?.position == 7100L)
    repo.saveHistory(newer.copy(episode = 1, positionMillis = 2000, watchedAt = 4400))
    repo.reloadFromPreferences()
    check(repo.historyFor(bid)?.episode == 3 && repo.historyFor(bid)?.positionMillis == 2000L)
    check(repo.episodeProgress(bid, "line:beta", 1)?.position == 6000L)
    check(repo.setFavorite(repo.getMovie(bid)!!, false))
    check(repo.setFavorite(repo.getMovie(aid)!!, true))
    check(repo.isFavorite(bid) && repo.favorites.size == 2)
    repo.clearHistory()
    check(repo.history.isEmpty() && repo.isFavorite(bid))
    AppBackupManager.restoreToPreferences(context, snapshot)
    repeat(2) { repo.reloadFromPreferences() }
    check(repo.historyFor(aid)?.positionMillis == 31400L && repo.favorites.size == 2)
    check(repo.episodeProgress(bid,"line:beta",3)?.position == 7100L)
    check(JSONArray(prefs.getString("history","")).length() == 3)
    val mixed = JSONArray().put(row(bid, "line:beta", 1, 3000)).put(JSONObject()).put(row(aid, "line:alpha", 2, 2000))
    prefs.edit().putString("history", mixed.toString()).commit()
    repo.reloadFromPreferences()
    check(repo.aliases(bid).contains(aid) && repo.history.single().displayEpisode == 3)
    repo.saveHistory(WatchHistory(bid, 2, 5000, 90000, 4500, "line:beta"))
    repo.reloadFromPreferences()
    check(repo.episodeProgress(aid, "line:alpha", 3)?.position == 31400L)
    check(prefs.getString("unreadable-v1-history", "") == mixed.toString())
    check(repo.historyFor(aid)?.positionMillis == 5000L)
    val downloaded = repo.getMovie(aid)!!.copy(id = "tvbox:offline:91")
    repo.attachOfflineMovie(downloaded, listOf(PlaybackRoute("download","离线",listOf(
        Episode(1,"第1集",""), Episode(2,"第2集","https://example.invalid/cache/2.mp4")))))
    check(repo.episodeProgress(downloaded.id, "download", 2)?.position == 5000L)
    repo.saveHistory(WatchHistory(downloaded.id, 2, 12345, 90000, 5000, "download"))
    repo.reloadFromPreferences()
    check(repo.getEpisodes(downloaded.id).single().number == 2)
    check(repo.historyFor(aid)?.positionMillis == 12345L && repo.historyFor(aid)?.episode == 2)
    val done = CountDownLatch(1)
    var actual: WorkIndex? = null
    val rows = workVersions(listOf(newer, newer.copy(movieId = bid, watchedAt = 1000)),
        listOf(repo.getMovie(bid)!!, repo.getMovie(aid)!!), repo::getMovie)
    WorkDatabase.submit(context, rows) { actual = it; done.countDown() }
    check(done.await(10, TimeUnit.SECONDS))
    check(actual?.favoriteIds == listOf(bid) && actual?.historyIds == listOf(aid))
    check(actual?.aliases(aid, null) == setOf(aid, bid))
}
