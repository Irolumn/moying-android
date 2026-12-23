package com.moying.app

/** 片源声明的 JSON 解析接口；请求头仅用于调用该接口。 */
data class PlaybackResolver(
    val urlTemplate: String,
    val urlField: String = "url",
    val requestHeaders: Map<String, String> = emptyMap(),
)

/** 一集及其播放配置；需要解析时，url 为片源提供的原始地址。 */
data class Episode(
    val number: Int,
    val name: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val resolver: PlaybackResolver? = null,
)

/** 一条真实播放线路；剧集顺序只在该线路内部有意义。 */
data class PlaybackRoute(val id: String, val name: String, val episodes: List<Episode>) {
    // Build once for the episode picker, even for shows with hundreds of episodes.
    @Volatile private var transferCache: Pair<Movie, Map<String, Int>>? = null
    internal fun transferIndex(movie: Movie): Map<String, Int> {
        transferCache?.takeIf { it.first === movie }?.let { return it.second }
        val result = mutableMapOf<String, Int>()
        for (episode in episodes) {
            val key = episode.transferKey(movie, episodes.size == 1) ?: continue
            result[key] = if (key in result) -1 else episode.number
        }
        result.values.removeAll { it < 0 }
        transferCache = movie to result
        return result
    }
}

/** 数据入口；网络实现可替换此接口，页面无需感知 Mock。 */
interface MovieRepository {
    val categories: List<String>
    val history: List<WatchHistory>

    /** 输入：从零开始的页码、分类、关键词；输出：当前页和是否还有下一页。 */
    fun getMovies(page: Int, category: String, query: String = ""): MoviePage
    fun getMovie(id: String): Movie?
    fun historyFor(id: String): WatchHistory? = history.firstOrNull { it.movieId == id }

    /** 输入：影片 id；输出：这一部片的剧集列表（含播放地址）。Mock 实现返回空。 */
    fun getEpisodes(id: String): List<Episode> = emptyList()
    /** 输入影片 id；输出可直接播放或已声明解析接口的线路。 */
    fun getPlaybackRoutes(id: String): List<PlaybackRoute> = getEpisodes(id).takeIf { it.isNotEmpty() }
        ?.let { listOf(PlaybackRoute("default", "默认线路", it)) }.orEmpty()
    /** 按需加载详情与播放线路（例如 XBPQ 网页规则站），调用方须在 IO 线程执行。 */
    fun ensureMovieDetailLoaded(id: String): List<PlaybackRoute> = getPlaybackRoutes(id)
    /** 输入影片 id；输出其他站点中确认同名且含直链的影片，调用方在 IO 线程执行。 */
    /** 每个站点完成时在调用方协程上下文报告匹配项，取消协程即可停止查询。 */
    suspend fun findAlternatives(movieId: String, onMatches: (List<Movie>) -> Unit) {}
    /** 输入：片名和 HTTP(S) 媒体地址；输出：新增影片，地址无效时返回 null。 */
    fun addSource(title: String, url: String): Movie? = null

    /** 输入：观看记录；输出：无。相同影片覆盖旧进度并置顶。 */
    fun saveHistory(record: WatchHistory)
    fun deleteHistory(movieId: String)
    fun clearHistory()
}
