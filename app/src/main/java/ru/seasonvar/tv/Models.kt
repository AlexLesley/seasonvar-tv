package ru.seasonvar.tv

import java.io.Serializable

/** Плитка в каталоге. */
data class Item(
    val url: String,
    val title: String,
    val subtitle: String,
    val poster: String,
) : Serializable

data class Season(val title: String, val url: String, val current: Boolean)

/** Перевод (озвучка) и адрес его плейлиста. */
data class Translation(val id: String, val name: String, val playlistUrl: String) : Serializable

data class Episode(val id: String, val title: String) : Serializable

data class SeriesPage(
    val url: String,
    val title: String,
    val poster: String,
    val description: String,
    val info: List<String>,
    val seasons: List<Season>,
    val translations: List<Translation>,
)
