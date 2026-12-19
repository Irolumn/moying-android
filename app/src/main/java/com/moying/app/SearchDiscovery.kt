package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** 空查询只展示当前片单上的建议。点按填词搜索，避免未确认就播放或写入观看历史。 */
@Composable
internal fun SearchDiscovery(
    sourceName: String,
    movies: List<Movie>,
    loading: Boolean,
    onPick: (String) -> Unit,
) {
    val picks = remember(movies) { discoveryTitles(movies) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
            AppIcon(Theme.IconPaths.Search, Modifier.size(17.dp), tint = Theme.Colors.Accent)
            AppText(if (picks.isEmpty()) "搜索范围" else "试试这些片名", style = Theme.Type.Label)
            AppText(sourceName, Modifier.weight(1f), style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 1)
        }
        if (picks.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium)) {
                items(picks, key = { it.title }) { movie ->
                    Column(
                        Modifier.width(88.dp).clip(RoundedCornerShape(12.dp))
                            .hapticClickable { onPick(movie.title.trim()) }
                            .semantics { role = Role.Button },
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        AssetImage(
                            movie.poster, movie.title,
                            Modifier.fillMaxWidth().aspectRatio(Theme.Size.CoverAspect)
                                .clip(RoundedCornerShape(12.dp)).background(Theme.Colors.PosterFallback)
                                .clearAndSetSemantics { },
                            alignment = HeroPosterAlignment,
                            placeholder = { CinemaStandIn(movie.id) },
                        )
                        AppText(movie.title, style = Theme.Type.Caption, maxLines = 2)
                    }
                }
            }
        } else {
            AppText(
                if (loading) "片单正在加载，可以直接输入片名。" else "输入片名或演职员姓名，也能查找历史和收藏。",
                style = Theme.Type.Body, color = Theme.Colors.Secondary,
            )
        }
    }
}
