/*
 * Function Calling App-Control Engine for Momo (墨墨).
 * Gives Momo direct, safe, confirmation-guarded control over MoYing's real catalog,
 * playback, history resume, favorites, custom collections, sleep timer, player controls,
 * visual moment bookmarks, and viewing diaries.
 */
package com.moying.app

import android.content.Context
import androidx.compose.runtime.Immutable
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

@Immutable
internal data class AiMovieCard(
    val movieId: String,
    val title: String,
    val subtitle: String,
    val sourceName: String = "",
    val isFavorite: Boolean = false,
    val resumeLabel: String = "",
)

@Immutable
internal data class AiBookmarkCard(
    val bookmarkId: String,
    val movieId: String,
    val movieTitle: String,
    val episode: Int,
    val episodeName: String,
    val positionMillis: Long,
    val note: String,
    val routeId: String? = null,
)

@Immutable
internal data class AiPendingConfirmation(
    val id: String,
    val toolName: String,
    val title: String,
    val detail: String,
    val confirmLabel: String = "确认执行",
    val destructive: Boolean = false,
)

internal data class AiToolOutcome(
    val toolOutput: String,
    val stepLabel: String? = null,
    val searchingLabel: String? = null,
    val movieCards: List<AiMovieCard> = emptyList(),
    val bookmarkCards: List<AiBookmarkCard> = emptyList(),
    val needsViewer: Boolean = false,
)

/** Live bridge from PlayerScreen allowing Momo to control the active playback session. */
internal interface AiPlayerBridge {
    val currentMovie: Movie
    val currentEpisode: Int
    val currentPositionMillis: Long
    val currentDurationMillis: Long
    val currentSubtitle: String

    fun skipIntro(): String
    fun seekToSeconds(seconds: Long): String
    fun seekRelativeSeconds(deltaSeconds: Long): String
    fun setPlaying(play: Boolean): String
    fun selectEpisode(episode: Int): String
    fun nextEpisode(): String
    fun switchSource(): String
    fun openOfflineCachePicker(): String
    suspend fun saveMomentBookmark(note: String): MomentBookmark?
    fun jumpToMomentBookmark(bookmark: MomentBookmark): Boolean
}

internal interface AiAppToolHost {
    val watching: Boolean
    val supportsDiary: Boolean get() = false

    fun toolSearchingLabel(name: String, args: JSONObject): String? =
        AiToolPolicy.searchingLabel(name, args)

    suspend fun executeAppTool(
        name: String,
        args: JSONObject,
        confirm: suspend (AiPendingConfirmation) -> Boolean,
    ): AiToolOutcome
}

/** Pure-Kotlin schema definitions, confirmation guard policy, and fuzzy bookmark/library matchers. */
internal object AiToolPolicy {
    val appToolNames: Set<String> = setOf(
        "source_status",
        "refresh_sources",
        "search_library",
        "play_movie",
        "resume_watching",
        "toggle_favorite",
        "manage_collection",
        "set_sleep_timer",
        "control_player",
        "save_moment_bookmark",
        "find_moment_bookmarks",
        "write_viewing_diary",
    )

    fun isAppTool(name: String): Boolean = name in appToolNames

    fun searchingLabel(name: String, args: JSONObject): String? = when (name) {
        "source_status" -> "查看片源状态"
        "refresh_sources" -> "同步小盒片源"
        "search_library" -> {
            val q = args.optString("query").trim().take(18)
            if (q.isNotBlank()) "翻片库找「$q」" else "翻片库找片"
        }
        "play_movie" -> "准备打开播放"
        "resume_watching" -> "查找上次观看进度"
        "toggle_favorite" -> "更新收藏状态"
        "manage_collection" -> "整理片单"
        "set_sleep_timer" -> "设置观影定时"
        "control_player" -> "控制播放器"
        "save_moment_bookmark" -> "保存精彩书签"
        "find_moment_bookmarks" -> "翻找精彩书签"
        "write_viewing_diary" -> "整理观影日记"
        else -> null
    }

    /**
     * Pure-Kotlin confirmation policy guard (unit-testable without org.json runtime):
     * pauses for explicit viewer approval on destructive actions, batch mutations (>3),
     * or high-bandwidth offline downloads.
     */
    fun evaluateConfirmation(
        name: String,
        action: String,
        collectionName: String = "",
        titles: List<String> = emptyList(),
    ): AiPendingConfirmation? = when (name) {
        "manage_collection" -> {
            val normalizedAction = action.trim().lowercase(Locale.ROOT)
            val colName = collectionName.trim().ifBlank { "未命名片单" }
            when {
                normalizedAction == "delete_collection" -> AiPendingConfirmation(
                    id = "cfm_" + UUID.randomUUID().toString().take(8),
                    toolName = name,
                    title = "删除片单「$colName」？",
                    detail = "删除后片单分组会被移除（不会删掉原收藏或观看历史）。",
                    confirmLabel = "确认删除",
                    destructive = true,
                )
                normalizedAction == "remove" -> AiPendingConfirmation(
                    id = "cfm_" + UUID.randomUUID().toString().take(8),
                    toolName = name,
                    title = "从片单「$colName」移出影片？",
                    detail = if (titles.isNotEmpty()) "将移出：${titles.take(5).joinToString("、")}" else "将移出指定影片。",
                    confirmLabel = "确认移出",
                    destructive = true,
                )
                normalizedAction == "add" && titles.size > 3 -> AiPendingConfirmation(
                    id = "cfm_" + UUID.randomUUID().toString().take(8),
                    toolName = name,
                    title = "批量加入 ${titles.size} 部作品到「$colName」？",
                    detail = titles.take(6).joinToString("、") + if (titles.size > 6) " 等" else "",
                    confirmLabel = "批量加入",
                    destructive = false,
                )
                else -> null
            }
        }
        "control_player" -> {
            if (action.trim().equals("open_cache", ignoreCase = true)) {
                AiPendingConfirmation(
                    id = "cfm_" + UUID.randomUUID().toString().take(8),
                    toolName = name,
                    title = "打开离线缓存选集？",
                    detail = "缓存剧集会消耗较大流量和本机存储空间，确认后为你打开缓存选集面板。",
                    confirmLabel = "打开缓存",
                    destructive = false,
                )
            } else null
        }
        else -> null
    }

    fun confirmationFor(name: String, args: JSONObject): AiPendingConfirmation? =
        evaluateConfirmation(
            name = name,
            action = args.optString("action"),
            collectionName = args.optString("collection_name"),
            titles = extractStringArray(args, "titles"),
        )

    fun extractStringArray(args: JSONObject, key: String): List<String> {
        val out = mutableListOf<String>()
        val arr = args.optJSONArray(key)
        if (arr != null) {
            for (i in 0 until arr.length()) {
                arr.optString(i).trim().takeIf { it.isNotBlank() }?.let(out::add)
            }
        } else {
            val single = args.optString(key).trim()
            if (single.isNotBlank()) {
                single.split(',', '，', '、', '\n').map { it.trim() }.filter { it.isNotBlank() }.forEach(out::add)
            }
        }
        return out.distinct()
    }

    fun scoreBookmarkMatch(bookmark: MomentBookmark, query: String): Int {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return 10
        val haystack = "${bookmark.movieTitle} ${bookmark.note} ${bookmark.episodeName}".lowercase(Locale.ROOT)
        if (haystack.contains(q)) return 100
        val tokens = q.split(Regex("""[\s,，。？！、；：·《》]+""")).filter { it.length >= 2 }
        var score = 0
        for (t in tokens) {
            if (t in haystack) score += 28
        }
        // CJK bigram overlap handles natural Chinese descriptions like "熊猫被误认为大王"
        val qCompact = q.filter { it.isLetterOrDigit() }
        val hCompact = haystack.filter { it.isLetterOrDigit() }
        if (qCompact.length >= 2 && hCompact.length >= 2) {
            val qBigrams = (0 until qCompact.length - 1).mapTo(hashSetOf()) { qCompact.substring(it, it + 2) }
            var hits = 0
            for (bg in qBigrams) {
                if (bg in hCompact) hits++
            }
            score += hits * 9
        }
        return score
    }

    fun buildToolsSpec(
        watching: Boolean,
        webSearch: Boolean,
        appTools: Boolean,
    ): JSONArray {
        val arr = JSONArray()
        if (webSearch) {
            val web = webSearchToolSpec()
            for (i in 0 until web.length()) arr.put(web.get(i))
        }
        if (!appTools) return arr

        fun addTool(name: String, description: String, props: JSONObject, required: List<String> = emptyList()) {
            val params = JSONObject()
                .put("type", "object")
                .put("properties", props)
            if (required.isNotEmpty()) {
                params.put("required", JSONArray().apply { required.forEach(::put) })
            }
            arr.put(
                JSONObject()
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", name)
                            .put("description", description)
                            .put("parameters", params),
                    ),
            )
        }

        addTool("source_status", "查看本机片源数量、小盒默认片源同步状态。不能据此断言每个片源可播放。", JSONObject())
        addTool("refresh_sources", "仅当用户明确要求刷新或同步片源时，更新小盒默认清单。播放卡顿换源请用 control_player.switch_source。", JSONObject())
        addTool(
            name = "search_library",
            description = "在墨映真实片库与优选片源中搜索影视作品（支持片名、演员名、导演名或题材关键词），返回影片列表（含 movie_id、评分、集数、片源与播放进度），并在聊天气泡里直接展示可点击播放卡片。",
            props = JSONObject()
                .put("query", JSONObject().put("type", "string").put("description", "片名、演员名、导演或类型关键词，例如：大王别慌张、沈腾、少爷和我"))
                .put("limit", JSONObject().put("type", "integer").put("description", "返回条数上限，默认 6，最多 10")),
            required = listOf("query"),
        )
        addTool(
            name = "play_movie",
            description = "直接在墨映播放器中打开并播放指定影片。优先传 search_library 返回的 movie_id；若未先搜索也可直接传片名 title，支持指定第几集 episode。",
            props = JSONObject()
                .put("movie_id", JSONObject().put("type", "string").put("description", "search_library 返回的精确 movie_id"))
                .put("title", JSONObject().put("type", "string").put("description", "影片中文名（当不知道 movie_id 时使用）"))
                .put("episode", JSONObject().put("type", "integer").put("description", "可选：从第几集开始播放，从 1 开始")),
        )
        addTool(
            name = "resume_watching",
            description = "查找观看历史并直接恢复上次播放进度（如「接着昨天的看」「继续看昨天那部剧」）。不传 title 时默认续播最近观看的一部。",
            props = JSONObject()
                .put("title", JSONObject().put("type", "string").put("description", "可选：想续播的具体片名；留空则续播最近看过的一部")),
        )
        addTool(
            name = "toggle_favorite",
            description = "将当前正在观看的影片或指定影片加入收藏（或取消收藏）。",
            props = JSONObject()
                .put("title", JSONObject().put("type", "string").put("description", "可选：片名；正在观影时留空默认操作当前播放影片"))
                .put("movie_id", JSONObject().put("type", "string").put("description", "可选：精确 movie_id"))
                .put("favorite", JSONObject().put("type", "boolean").put("description", "true 表示加入收藏，false 表示取消收藏，默认 true")),
        )
        addTool(
            name = "manage_collection",
            description = "管理观众的个人片单/收藏夹（查看列表、新建片单、把影片加入片单、移出或删除片单）。例如「把这几部放进下饭剧片单」。",
            props = JSONObject()
                .put("action", JSONObject().put("type", "string").put("description", "操作类型：list / create / add / remove / delete_collection"))
                .put("collection_name", JSONObject().put("type", "string").put("description", "片单名称，例如：下饭剧、周末悬疑"))
                .put("titles", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")).put("description", "要加入或移出的片名列表（正在观影且只操作当前片时可留空）")),
            required = listOf("action"),
        )
        addTool(
            name = "set_sleep_timer",
            description = "设置或取消墨映观影定时提醒/定时停止播放（如「今晚看两个小时就提醒我」-> minutes=120；「取消定时」-> minutes=0）。",
            props = JSONObject()
                .put("minutes", JSONObject().put("type", "integer").put("description", "定时分钟数，1 到 480；传 0 表示取消定时")),
            required = listOf("minutes"),
        )
        addTool(
            name = "find_moment_bookmarks",
            description = "按描述、台词关键词或片名检索观众保存过的精彩观影书签，支持直接跳转播放对应瞬间（如「上次那个熊猫被误认为大王的搞笑片段在哪？」）。",
            props = JSONObject()
                .put("query", JSONObject().put("type", "string").put("description", "想找的片段描述、梗或片名关键词；留空则列出最近书签"))
                .put("jump_to_first", JSONObject().put("type", "boolean").put("description", "当用户明确想直接跳转重温且命中高相关书签时传 true")),
        )
        addTool(
            name = "write_viewing_diary",
            description = "结合当前或指定影片的聊天记录、书签与观影回忆，为观众写一篇个人 AI 观影日记并保存到墨映日记本。",
            props = JSONObject()
                .put("title", JSONObject().put("type", "string").put("description", "可选：影片名；正在观影时留空默认写当前影片")),
        )
        if (watching) {
            addTool(
                name = "control_player",
                description = "直接控制当前正在播放的视频播放器：跳过片头(skip_intro)、跳转到指定秒数(seek)、相对快进/快退秒数(seek_relative)、暂停(pause)、继续播放(play)、下一集(next_episode)、切换指定集数(select_episode)、卡顿换源并保留进度(switch_source)、打开缓存选集(open_cache，需确认)。",
                props = JSONObject()
                    .put("action", JSONObject().put("type", "string").put("description", "skip_intro / seek / seek_relative / pause / play / next_episode / select_episode / switch_source / open_cache"))
                    .put("position_seconds", JSONObject().put("type", "integer").put("description", "当 action=seek 时目标秒数"))
                    .put("offset_seconds", JSONObject().put("type", "integer").put("description", "当 action=seek_relative 时的偏移秒数，正数快进、负数快退"))
                    .put("episode", JSONObject().put("type", "integer").put("description", "当 action=select_episode 时的目标集数")),
                required = listOf("action"),
            )
            addTool(
                name = "save_moment_bookmark",
                description = "立刻把当前播放的精彩瞬间保存为观影书签（自动记录当前时间、抓帧缩略图、字幕与简短描述），例如「这一段太好笑了，帮我记下来」。",
                props = JSONObject()
                    .put("note", JSONObject().put("type", "string").put("description", "简短生动的片段备注（建议 6~32 字，带梗或画面关键词，方便以后检索）")),
            )
        }
        return arr
    }

    fun toolGuidance(aiName: String, watching: Boolean, webSearch: Boolean): String = buildString {
        append("\n\n【你的墨映内置操作能力（Function Calling 工具）】\n")
        append("你是真正生活在墨映里的观影搭子「$aiName」，不仅能聊天，还能直接调用工具操作墨映。\n")
        append("只要观众让你找片、播片、续播、收藏、整理片单、按演员找作品、设定时提醒、找/存精彩书签、写观影日记")
        if (watching) append("，或控制当前播放（跳过片头、跳转进度、暂停/播放、换源、打开缓存选集）")
        append("，请直接调用对应的工具执行，不要推辞说“我无法操作播放器”或教用户自己去点菜单！\n")
        append("执行准则：\n")
        append("1. 若观众说「找一部像《xxx》一样的搞笑短剧，直接放吧」，可先调用 search_library 搜出真实可播片源，挑出最贴合口味与评分的一部，再调用 play_movie 直接开播，最后用自然松弛的一两句话告诉观众你挑了什么、为什么挑它、已经放上了。\n")
        append("2. 绝不假装已经完成操作：必须等工具返回成功结果后再告知观众；若工具返回需要确认并被观众取消，礼貌回应即可；若片库暂未搜到，坦诚说明并给出替代建议。\n")
        append("3. 普通搜片、播片、续播、收藏、存书签、换源、跳片头直接执行；涉及删除片单、移出条目、批量操作或大流量缓存下载时，系统会自动弹出确认卡片，你只需正常调用工具即可。\n")
        append("同名、不同年份或多季时先让观众选，不自行猜 movie_id。明确年份时可传片名加括号年份，如《重逢》(2020)，季数保留在片名里。\n")
        if (webSearch) {
            append("4. 查站外剧情详解/影评/演员作品名用 web_search + read_webpage；在墨映里找可播片源/播片用 search_library + play_movie，可先联网查出演员或片名再搜墨映片库。")
        }
    }
}

private val momoReleaseYear = Regex("""[（(]\s*((?:19|20)\d{2})\s*[）)]$""")

/** A fuzzy result is a suggestion. Only one unambiguous work can be acted upon. */
internal class MomoTitle(raw: String) {
    private val suffix = momoReleaseYear.find(raw.trim())
    private val year = suffix?.groupValues?.get(1)
    private val query = parseFilmQuery(raw.trim().removeSuffix(suffix?.value.orEmpty())
        .trim().removeSurrounding("《", "》"))
    val keyword = query.keyword
    val episode = query.episode

    fun matches(movie: Movie): Boolean =
        keyword.isNotBlank() && parseFilmQuery(movie.title).keyword.equals(keyword, ignoreCase = true) &&
            query.accepts(movie) && (year == null || movie.year.trim().take(4) == year)

    fun candidates(pool: List<Movie>): List<Movie> = pool.filter {
        !it.id.isDeviceMovieId() && "直播" !in it.status && matches(it)
    }.distinctBy { it.workKey() }
}

/** Concrete runtime host bridging Momo's tool calls to real MoYing repositories, stores, and player controls. */
internal class MoyingAiAppHost(
    private val context: Context,
    private val repository: MovieRepository?,
    private val collectionsStore: LibraryCollectionsStore? = null,
    private val bookmarkStore: MomentBookmarksStore? = null,
    private val sleepTimer: SleepTimerState? = null,
    private val onSelectSleepTimer: ((Int?) -> Unit)? = null,
    private val onOpenMovie: ((Movie, WatchHistory?) -> Unit)? = null,
    private val onOpenBookmark: ((MomentBookmark) -> Unit)? = null,
    private val onSearchInApp: ((String) -> Unit)? = null,
    private val onWriteDiary: (suspend (Movie) -> String)? = null,
    private val playerBridge: AiPlayerBridge? = null,
) : AiAppToolHost {
    override val watching: Boolean get() = playerBridge != null
    override val supportsDiary: Boolean get() = onWriteDiary != null

    private val tvBox: TvBoxMovieRepository? get() = repository as? TvBoxMovieRepository

    // Also check the full result when a model asks for limit=1, then picks a movie_id.
    private val ambiguousIds = mutableSetOf<String>()

    override suspend fun executeAppTool(
        name: String,
        args: JSONObject,
        confirm: suspend (AiPendingConfirmation) -> Boolean,
    ): AiToolOutcome {
        AiToolPolicy.confirmationFor(name, args)?.let { pendingConfirm ->
            val approved = confirm(pendingConfirm)
            if (!approved) {
                return AiToolOutcome(
                    toolOutput = "用户取消了操作：${pendingConfirm.title}",
                    stepLabel = "已取消：${pendingConfirm.title}",
                    needsViewer = true,
                )
            }
        }
        if (name == "play_movie" || name == "toggle_favorite") {
            val id = args.optString("movie_id").trim()
            if (id in ambiguousIds) {
                val movie = repository?.getMovie(id) ?: return AiToolOutcome("这张影片卡已失效，请重新搜片。", needsViewer = true)
                val action = if (name == "play_movie") "播放" else if (args.optBoolean("favorite", true)) "收藏" else "取消收藏"
                val detail = listOf(movieToCard("", movie).subtitle, movie.director, movie.cast.take(22), movie.sourceCredit)
                    .filter { it.isNotBlank() }.joinToString(" · ")
                if (!confirm(AiPendingConfirmation(UUID.randomUUID().toString(), name,
                        "有多个版本，确定$action《${movie.title}》吗？", detail, "确认$action"))) {
                    return AiToolOutcome("已取消，可以在影片卡里选择你想要的版本。", needsViewer = true)
                }
            }
        }
        return when (name) {
            "source_status", "refresh_sources" -> {
                val box = tvBox ?: return AiToolOutcome("当前没有可管理的片源。")
                val report = if (name == "refresh_sources") box.refreshDefaultSites() else box.defaultFeed.status
                val all = box.sources
                val automatic = if (box.defaultFeed.enabled) "每 6 小时自动检查" else "自动同步已暂停"
                val imported = all.count { it.id.startsWith("import:") }
                val builtIn = all.count { it.id.startsWith("xh-") }
                AiToolOutcome("$report。\n默认 $builtIn 个，手动导入 $imported 个。$automatic。")
            }
            "search_library" -> runSearchLibrary(args)
            "play_movie" -> runPlayMovie(args)
            "resume_watching" -> runResumeWatching(args)
            "toggle_favorite" -> runToggleFavorite(args)
            "manage_collection" -> runManageCollection(args)
            "set_sleep_timer" -> runSetSleepTimer(args)
            "control_player" -> runControlPlayer(args)
            "save_moment_bookmark" -> runSaveBookmark(args)
            "find_moment_bookmarks" -> runFindBookmarks(args)
            "write_viewing_diary" -> runWriteDiary(args)
            else -> AiToolOutcome("未知工具：$name")
        }
    }

    private suspend fun searchPlayableMovies(query: String, limit: Int): List<Pair<String, Movie>> {
        val repo = repository ?: return emptyList()
        val keyword = query.trim()
        if (keyword.isBlank()) return emptyList()
        val collected = LinkedHashMap<String, Pair<String, Movie>>()
        fun addMatch(sourceLabel: String, movie: Movie) {
            if (movie.id.isDeviceMovieId() || "直播" in movie.status) return
            collected.putIfAbsent(movie.workKey(), sourceLabel to movie)
        }

        // 1. Instant local cache hits across all configured sources, history & favorites
        tvBox?.searchCachedMatchesAcrossSources(keyword)?.forEach { (src, movie) ->
            addMatch(src.name, movie)
        }
        repo.history.forEach { rec ->
            val m = repo.getMovie(rec.movieId) ?: return@forEach
            if (m.matchesSearchKeyword(keyword)) addMatch("最近看过", m)
        }
        tvBox?.favorites?.forEach { m ->
            if (m.matchesSearchKeyword(keyword)) addMatch("我的收藏", m)
        }

        // 2. Live cross-source query (up to 4 healthy sources in parallel within 5.5s)
        val box = tvBox
        if (box != null && collected.size < limit) {
            val preferred = box.preferredSources(box.sources.filter { it.id != "local" && it.format != "m3u" })
            val selected = preferred.firstOrNull { it.id == box.selectedSourceId }
            val activeSources = (listOfNotNull(selected) + preferred.filter { it.format == "cms" }.take(2) + preferred)
                .distinctBy { it.id }.take(4)
            // Each source owns its deadline. A slow rule must not discard completed CMS results.
            val slots = Semaphore(3)
            coroutineScope {
                activeSources.map { src ->
                    async {
                        val page = withTimeoutOrNull(5_500L) {
                            slots.withPermit {
                                try {
                                    SourceRequests.run {
                                        box.getCatalogMovies(src.id, Catalog.FirstPage, CatalogRecommend, keyword, emptyMap())
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) { null }
                            }
                        }
                        src.name to page?.items.orEmpty()
                    }
                }.awaitAll()
            }.forEach { (srcName, items) ->
                items.forEach { movie -> addMatch(srcName, movie) }
            }
        } else if (box == null && collected.size < limit) {
            val page = withContext(Dispatchers.IO) {
                runCatching { repo.getMovies(Catalog.FirstPage, CatalogRecommend, keyword) }.getOrNull()
            }
            page?.items.orEmpty().forEach { addMatch("当前片源", it) }
        }

        val ranked = collected.values.sortedBy { it.second.searchMatchRank(keyword) }
        ranked.groupBy { parseFilmQuery(it.second.title).keyword.lowercase(Locale.ROOT) }.values
            .filter { it.size > 1 }.forEach { group -> group.forEach { ambiguousIds += it.second.id } }
        return ranked
    }

    private fun movieToCard(sourceName: String, movie: Movie): AiMovieCard {
        val rec = repository?.historyFor(movie.id)
        val resumeLabel = rec?.let {
            val ep = episodeLabel(movie, it.displayEpisode)
            val pos = if (it.positionMillis > 10_000L) " · ${formatTime(it.positionMillis)}" else ""
            "续播 $ep$pos"
        }.orEmpty()
        val meta = listOf(
            movie.year.trim().take(4),
            movie.genres.ifBlank { movie.category }.trim().take(18),
            movie.score.trim().takeIf { it.isNotBlank() && it != "0" && it != "0.0" }?.let { "${it}分" }.orEmpty(),
            if (movie.episodeCount > 1) "${movie.episodeCount}集" else "",
        ).filter { it.isNotBlank() }.joinToString(" · ")
        return AiMovieCard(
            movieId = movie.id,
            title = movie.title,
            subtitle = meta.ifBlank { movie.status.ifBlank { "可立即播放" } },
            sourceName = sourceName.ifBlank { movie.sourceCredit.removePrefix("片源：") },
            isFavorite = tvBox?.isFavorite(movie.id) == true,
            resumeLabel = resumeLabel,
        )
    }

    private suspend fun runSearchLibrary(args: JSONObject): AiToolOutcome {
        val query = args.optString("query").trim()
        if (query.isBlank()) return AiToolOutcome("请提供要搜索的片名、演员或关键词。")
        val limit = args.optInt("limit", 6).coerceIn(1, 10)
        val hits = searchPlayableMovies(query, 10).take(limit)
        if (hits.isEmpty()) {
            return AiToolOutcome(
                toolOutput = "这次没找到「$query」，可以换短一点的关键词，或在搜索页试试其他片源。",
                stepLabel = "片库搜索「${query.take(18)}」→ 暂未命中",
            )
        }
        val cards = hits.map { (src, m) -> movieToCard(src, m) }
        val summary = buildString {
            appendLine("墨映片库搜到 ${hits.size} 部可播放影片（版本明确时可用 movie_id 播放）：")
            hits.forEachIndexed { idx, (src, m) ->
                val fav = if (tvBox?.isFavorite(m.id) == true) " [已收藏]" else ""
                val hist = repository?.historyFor(m.id)?.let { " [看过第${it.displayEpisode}集 ${formatTime(it.positionMillis)}]" }.orEmpty()
                val cast = m.cast.trim().take(36).let { if (it.isNotBlank()) " 主演:$it" else "" }
                appendLine("${idx + 1}. movie_id=\"${m.id}\" 《${m.title}》 (${m.year} ${m.genres.ifBlank { m.category }} ${if (m.episodeCount > 1) "${m.episodeCount}集" else "电影"} 评分:${m.score.ifBlank { "未知" }} 来源:$src)$fav$hist$cast")
            }
        }
        return AiToolOutcome(
            toolOutput = summary,
            stepLabel = "搜片「${query.take(18)}」· 找到 ${hits.size} 部",
            movieCards = cards,
        )
    }

    private fun askForMovie(title: String, alternatives: List<Movie>): AiToolOutcome {
        val options = alternatives.distinctBy { it.workKey() }.take(6)
        val label = if (options.isEmpty()) "没找到对应的影片" else "请确认影片版本"
        val text = when (options.size) {
            0 -> "没找到《$title》的准确版本，能再给我一个片名或年份吗？"
            1 -> "只找到相似的《${options.first().title}》。是这部吗？"
            else -> "《$title》有几个可能的版本。你想要哪部？可以点卡片，或告诉我年份、季数。"
        }
        return AiToolOutcome(text, stepLabel = label, needsViewer = true,
            movieCards = options.map { movieToCard(it.director.take(16), it) })
    }

    private data class Target(val movie: Movie? = null, val alternatives: List<Movie> = emptyList())

    private suspend fun resolveMovieByArgs(args: JSONObject, allowCurrentFallback: Boolean): Target {
        val id = args.optString("movie_id").trim()
        val title = args.optString("title").trim()
        val request = MomoTitle(title)
        if (id.isNotBlank()) {
            val movie = repository?.getMovie(id)?.takeUnless { it.id.isDeviceMovieId() || "直播" in it.status }
            if (movie == null || title.isBlank() || request.matches(movie)) return Target(movie)
            return Target(alternatives = listOf(movie))
        }
        if (title.isBlank()) return Target(playerBridge?.currentMovie?.takeIf { allowCurrentFallback })
        val pool = searchPlayableMovies(request.keyword, 10).map { it.second }.toMutableList()
        playerBridge?.currentMovie?.takeIf(request::matches)?.let { pool.add(0, it) }
        val matches = request.candidates(pool)
        return Target(matches.singleOrNull(), matches.ifEmpty { pool.take(4) })
    }

    private suspend fun runPlayMovie(args: JSONObject): AiToolOutcome {
        val target = resolveMovieByArgs(args, allowCurrentFallback = false)
        val movie = target.movie ?: return askForMovie(args.optString("title").ifBlank { "指定影片" }, target.alternatives)
        val requestedEp = args.optInt("episode", 0).takeIf { it > 0 } ?: MomoTitle(args.optString("title")).episode
        val existingHistory = repository?.historyFor(movie.id)
        val launchHistory = if (requestedEp == null) existingHistory else {
            if (tvBox?.getPlaybackRoutes(movie.id)?.isEmpty() == true) {
                withContext(Dispatchers.IO) { runCatching { tvBox?.ensureMovieDetailLoaded(movie.id) } }
            }
            parseFilmQuery(movie.title).copy(episode = requestedEp)
                .episodeTarget(movie, tvBox?.getPlaybackRoutes(movie.id).orEmpty(), existingHistory)
                ?: return AiToolOutcome("还没核实到《${movie.title}》第 ${requestedEp} 集，你可以打开影片手动选集。",
                    movieCards = listOf(movieToCard("", movie)), needsViewer = true)
        }
        val opener = onOpenMovie
        if (opener != null) {
            withContext(Dispatchers.Main) { opener(movie, launchHistory) }
            val epText = requestedEp?.let { "第${it}集" } ?: existingHistory?.let { "第${it.displayEpisode}集" }.orEmpty()
            return AiToolOutcome(
                toolOutput = "已为观众打开并开始播放《${movie.title}》${if (epText.isNotBlank()) "（$epText）" else ""}。",
                stepLabel = "直接开播《${movie.title.take(16)}》${if (epText.isNotBlank()) " · $epText" else ""}",
                movieCards = listOf(movieToCard("", movie)),
            )
        }
        return AiToolOutcome(
            toolOutput = "已找到《${movie.title}》，但当前界面不支持直接跳转播放，请提示观众点击下方影片卡片播放。",
            movieCards = listOf(movieToCard("", movie)),
        )
    }

    private suspend fun runResumeWatching(args: JSONObject): AiToolOutcome {
        val repo = repository ?: return AiToolOutcome("当前无法访问观看历史。")
        val titleFilter = args.optString("title").trim().removePrefix("《").removeSuffix("》")
        val candidates = repo.history
            .filterNot { it.movieId.isDeviceMovieId() }
            .sortedByDescending { it.watchedAt }
            .mapNotNull { rec -> repo.getMovie(rec.movieId)?.let { it to rec } }
        val match = if (titleFilter.isNotBlank()) {
            val request = MomoTitle(args.optString("title"))
            val choices = request.candidates(candidates.map { it.first })
            val selected = choices.singleOrNull() ?: return askForMovie(titleFilter, choices.ifEmpty {
                candidates.map { it.first }.filter { it.title.contains(request.keyword, ignoreCase = true) }
            })
            candidates.firstOrNull { it.first.id == selected.id }
        } else {
            candidates.firstOrNull()
        }
        if (match == null) {
            return AiToolOutcome(
                toolOutput = if (titleFilter.isNotBlank()) "观看历史里没有找到《$titleFilter》，可以用 search_library 搜片库试试。" else "本机暂无可续播的在线观看历史。",
                stepLabel = "未找到可续播历史",
            )
        }
        val (movie, rec) = match
        val opener = onOpenMovie
        if (opener != null) {
            withContext(Dispatchers.Main) { opener(movie, rec) }
            val ep = episodeLabel(movie, rec.displayEpisode)
            val pos = formatTime(rec.positionMillis)
            return AiToolOutcome(
                toolOutput = "已恢复续播《${movie.title}》（$ep · $pos）。",
                stepLabel = "续播《${movie.title.take(16)}》· $ep $pos",
                movieCards = listOf(movieToCard("观看历史", movie)),
            )
        }
        return AiToolOutcome("找到最近看过的《${movie.title}》，请点击下方卡片继续观看。", movieCards = listOf(movieToCard("观看历史", movie)))
    }

    private suspend fun runToggleFavorite(args: JSONObject): AiToolOutcome {
        val box = tvBox ?: return AiToolOutcome("当前片源模式不支持收藏操作。")
        val target = resolveMovieByArgs(args, allowCurrentFallback = true)
        val movie = target.movie ?: return askForMovie(args.optString("title").ifBlank { "指定影片" }, target.alternatives)
        if (movie.id.isDeviceMovieId()) return AiToolOutcome("本机隐私视频不支持加入在线收藏夹。")
        val targetFav = if (args.has("favorite")) args.optBoolean("favorite", true) else true
        val ok = box.changeMomoFavorite(movie, targetFav)
        return if (ok) {
            val verb = if (targetFav) "已收藏" else "已取消收藏"
            AiToolOutcome(
                toolOutput = "$verb《${movie.title}》。",
                stepLabel = "$verb《${movie.title.take(16)}》",
            )
        } else {
            AiToolOutcome("暂时无法更新《${movie.title}》的收藏状态（该片可能缺少可播线路）。")
        }
    }

    private suspend fun runManageCollection(args: JSONObject): AiToolOutcome {
        val store = collectionsStore ?: return AiToolOutcome("当前暂不可访问个人片单。")
        val action = args.optString("action").trim().lowercase(Locale.ROOT)
        val colName = LibraryCollectionsLogic.normalizeName(args.optString("collection_name"))
        val snap = store.snapshot
        when (action) {
            "list" -> {
                if (snap.collections.isEmpty()) {
                    return AiToolOutcome("观众目前还没有创建自定义片单，可以随时帮他新建，例如「下饭剧」。", stepLabel = "查看个人片单（空）")
                }
                val text = snap.collections.joinToString("\n") { col ->
                    val names = col.movieIds.mapNotNull { repository?.getMovie(it)?.title }.take(6)
                    "- 「${col.name}」（${col.movieIds.size} 部）${if (names.isNotEmpty()) "：${names.joinToString("、")}" else ""}"
                }
                return AiToolOutcome("当前个人片单如下：\n$text", stepLabel = "查看 ${snap.collections.size} 个片单")
            }
            "create" -> {
                if (colName.isBlank()) return AiToolOutcome("请提供想创建的片单名称。")
                val existing = snap.collections.firstOrNull { it.name.equals(colName, ignoreCase = true) }
                if (existing != null) return AiToolOutcome("片单「${existing.name}」已经存在了（共 ${existing.movieIds.size} 部）。")
                val created = withContext(Dispatchers.Main) { store.createCollection(colName) }
                return if (created != null) {
                    AiToolOutcome("已创建新片单「${created.name}」。", stepLabel = "新建片单「${created.name}」")
                } else {
                    AiToolOutcome("创建片单失败（可能已达数量上限 24 个）。")
                }
            }
            "delete_collection" -> {
                val target = snap.collections.firstOrNull { it.name.equals(colName, ignoreCase = true) }
                    ?: return AiToolOutcome("没有找到名为「$colName」的片单。")
                withContext(Dispatchers.Main) { store.deleteCollection(target.id) }
                return AiToolOutcome("已删除片单「${target.name}」。", stepLabel = "删除片单「${target.name}」")
            }
            "add", "remove" -> {
                if (colName.isBlank()) return AiToolOutcome("请指定片单名称。")
                val requestedTitles = AiToolPolicy.extractStringArray(args, "titles")
                val movies = mutableListOf<Movie>()
                if (requestedTitles.isEmpty() && playerBridge != null) {
                    movies += playerBridge.currentMovie
                } else {
                    for (t in requestedTitles.take(10)) {
                        val target = resolveMovieByArgs(JSONObject().put("title", t), false)
                        movies += target.movie ?: return askForMovie(t, target.alternatives)
                    }
                }
                if (movies.isEmpty()) {
                    return AiToolOutcome("没有在片库匹配到要操作的具体影片，请先核对片名。")
                }
                val targetCol = snap.collections.firstOrNull { it.name.equals(colName, ignoreCase = true) }
                    ?: if (action == "add") withContext(Dispatchers.Main) { store.createCollection(colName) } else null
                if (targetCol == null) return AiToolOutcome("没有找到片单「$colName」。")
                val touched = mutableListOf<String>()
                withContext(Dispatchers.Main) {
                    movies.forEach { m ->
                        if (m.id.isDeviceMovieId()) return@forEach
                        val aliases = tvBox?.aliases(m.id) ?: setOf(m.id)
                        val latestCol = store.snapshot.collections.firstOrNull { it.id == targetCol.id } ?: return@forEach
                        val alreadyIn = latestCol.movieIds.any { it in aliases }
                        if (action == "add" && !alreadyIn) {
                            tvBox?.let { box ->
                                if (!box.isFavorite(m.id) && box.getPlaybackRoutes(m.id).isNotEmpty()) {
                                    box.setFavorite(m, true)
                                }
                            }
                            store.toggleMovieInCollection(targetCol.id, m.id, aliases)
                            touched += m.title
                        } else if (action == "remove" && alreadyIn) {
                            store.toggleMovieInCollection(targetCol.id, m.id, aliases)
                            touched += m.title
                        }
                    }
                }
                val verb = if (action == "add") "放入" else "移出"
                val names = (touched.ifEmpty { movies.map { it.title } }).joinToString("、") { "《$it》" }
                return AiToolOutcome(
                    toolOutput = "已将 $names $verb「${targetCol.name}」片单。",
                    stepLabel = "$verb「${targetCol.name}」片单（${movies.size} 部）",
                )
            }
            else -> return AiToolOutcome("不支持的片单操作：$action")
        }
    }

    private suspend fun runSetSleepTimer(args: JSONObject): AiToolOutcome {
        val minutes = args.optInt("minutes", -1)
        if (minutes < 0 || minutes > 480) return AiToolOutcome("定时时长需在 0 到 480 分钟之间。")
        val setter = onSelectSleepTimer ?: sleepTimer?.let { st -> { m: Int? -> if (m == null) st.clear() else st.select(m) } }
            ?: return AiToolOutcome("当前页面暂不支持设置定时提醒。")
        withContext(Dispatchers.Main) {
            if (minutes == 0) setter(null) else setter(minutes)
        }
        return if (minutes == 0) {
            AiToolOutcome("已取消观影定时提醒。", stepLabel = "取消观影定时")
        } else {
            val readable = if (minutes >= 60 && minutes % 60 == 0) "${minutes / 60} 小时" else "$minutes 分钟"
            AiToolOutcome("已设置 $readable 后的观影定时暂停提醒。", stepLabel = "设定观影定时：$readable")
        }
    }

    private suspend fun runControlPlayer(args: JSONObject): AiToolOutcome {
        val bridge = playerBridge ?: return AiToolOutcome("当前不在播放界面，无法直接控制播放器。")
        val action = args.optString("action").trim().lowercase(Locale.ROOT)
        val result = withContext(Dispatchers.Main) {
            when (action) {
                "skip_intro" -> bridge.skipIntro()
                "seek" -> bridge.seekToSeconds(args.optLong("position_seconds", 0L).coerceAtLeast(0L))
                "seek_relative" -> bridge.seekRelativeSeconds(args.optLong("offset_seconds", 0L))
                "pause" -> bridge.setPlaying(false)
                "play" -> bridge.setPlaying(true)
                "next_episode" -> bridge.nextEpisode()
                "select_episode" -> bridge.selectEpisode(args.optInt("episode", 1).coerceAtLeast(1))
                "switch_source" -> bridge.switchSource()
                "open_cache" -> bridge.openOfflineCachePicker()
                else -> "不支持的播放器控制动作：$action"
            }
        }
        return AiToolOutcome(toolOutput = result, stepLabel = "播控：$result".take(42))
    }

    private suspend fun runSaveBookmark(args: JSONObject): AiToolOutcome {
        val bridge = playerBridge ?: return AiToolOutcome("当前不在播放页面，无法保存画面书签。")
        val rawNote = args.optString("note").trim()
        val fallbackNote = bridge.currentSubtitle.trim().take(28).ifBlank { "精彩瞬间" }
        val note = rawNote.ifBlank { fallbackNote }.take(MomentBookmarksLogic.MaxNoteLength)
        val saved = bridge.saveMomentBookmark(note)
            ?: return AiToolOutcome("保存精彩书签失败，请稍后再试。")
        val card = AiBookmarkCard(
            bookmarkId = saved.id,
            movieId = saved.movieId,
            movieTitle = saved.movieTitle,
            episode = saved.episode,
            episodeName = saved.episodeName,
            positionMillis = saved.positionMillis,
            note = saved.note,
            routeId = saved.routeId,
        )
        return AiToolOutcome(
            toolOutput = "已保存精彩观影书签：《${saved.movieTitle}》${saved.episodeName} ${formatTime(saved.positionMillis)}「${saved.note}」（含画面截图）。",
            stepLabel = "存下书签 · ${formatTime(saved.positionMillis)}「${saved.note.take(14)}」",
            bookmarkCards = listOf(card),
        )
    }

    private suspend fun runFindBookmarks(args: JSONObject): AiToolOutcome {
        val store = bookmarkStore ?: MomentBookmarksStore.get(context)
        val all = store.bookmarks
        if (all.isEmpty()) {
            return AiToolOutcome("观众还没有保存过任何精彩观影书签。看剧时说一句「帮我记下这一段」就能存下来。", stepLabel = "查找书签（暂无记录）")
        }
        val query = args.optString("query").trim()
        val jumpToFirst = args.optBoolean("jump_to_first", false)
        val ranked = all
            .map { bm -> bm to AiToolPolicy.scoreBookmarkMatch(bm, query) }
            .filter { (_, score) -> query.isBlank() || score >= 9 }
            .sortedByDescending { it.second }
            .take(5)
        if (ranked.isEmpty()) {
            return AiToolOutcome(
                toolOutput = "在已保存的 ${all.size} 条书签里没有找到和「$query」匹配的片段。最近的书签有：" +
                    all.take(3).joinToString("；") { "《${it.movieTitle}》${formatTime(it.positionMillis)}「${it.note}」" },
                stepLabel = "搜索书签「${query.take(14)}」→ 未命中",
            )
        }
        val cards = ranked.map { (bm, _) ->
            AiBookmarkCard(bm.id, bm.movieId, bm.movieTitle, bm.episode, bm.episodeName, bm.positionMillis, bm.note, bm.routeId)
        }
        val top = ranked.first().first
        var jumped = false
        if (jumpToFirst) {
            jumped = withContext(Dispatchers.Main) {
                when {
                    playerBridge != null && playerBridge.currentMovie.id == top.movieId -> playerBridge.jumpToMomentBookmark(top)
                    onOpenBookmark != null -> {
                        onOpenBookmark.invoke(top)
                        true
                    }
                    else -> false
                }
            }
        }
        val text = buildString {
            if (jumped) {
                appendLine("已直接跳转到最匹配的书签：《${top.movieTitle}》${top.episodeName} ${formatTime(top.positionMillis)}「${top.note}」。")
            } else {
                appendLine("找到 ${ranked.size} 条匹配的精彩书签（下方卡片可直接点击跳转）：")
            }
            ranked.forEachIndexed { idx, (bm, _) ->
                appendLine("${idx + 1}. 《${bm.movieTitle}》${bm.episodeName} ${formatTime(bm.positionMillis)}「${bm.note.ifBlank { "精彩片段" }}」")
            }
        }
        return AiToolOutcome(
            toolOutput = text,
            stepLabel = if (jumped) "跳转书签 · 《${top.movieTitle.take(10)}》${formatTime(top.positionMillis)}" else "找到 ${ranked.size} 条相关书签",
            bookmarkCards = cards,
        )
    }

    private suspend fun runWriteDiary(args: JSONObject): AiToolOutcome {
        val writer = onWriteDiary ?: return AiToolOutcome("当前暂未连接观影日记本。")
        val title = args.optString("title").trim()
        val pool = (listOfNotNull(playerBridge?.currentMovie) +
            repository?.history.orEmpty().sortedByDescending { it.watchedAt }.mapNotNull { repository?.getMovie(it.movieId) } +
            tvBox?.favorites.orEmpty()).filterNot { it.id.isDeviceMovieId() || "直播" in it.status }
        val movie = if (title.isBlank()) {
            playerBridge?.currentMovie?.takeUnless { it.id.isDeviceMovieId() }
                ?: pool.firstOrNull { repository?.historyFor(it.id) != null }
                ?: return AiToolOutcome("没有找到要写日记的作品，可以先告诉我具体片名。", needsViewer = true)
        } else {
            val choices = MomoTitle(title).candidates(pool)
            choices.singleOrNull() ?: return askForMovie(title, choices)
        }
        val result = writer(movie)
        return AiToolOutcome(toolOutput = result, stepLabel = "生成并保存观影日记")
    }
}
