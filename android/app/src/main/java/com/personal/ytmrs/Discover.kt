package com.personal.ytmrs

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Extra recommendations for Inicio, different on every load: a few genres and moods picked
 * at random, and mixes from songs listened to lately. Each one that fails is just left out.
 */
object Discover {
    private val genres = listOf(
        "Pop latino", "Reggaetón", "Cumbia", "Rock en español", "Banda", "Corridos tumbados", "Salsa", "Bachata",
        "Balada romántica", "Hip hop", "Electrónica", "Indie", "Jazz", "Música clásica", "Lo-fi", "K-pop",
        "Rock clásico", "Metal", "R&B", "Regional mexicano", "Mariachi", "Norteño", "Vallenato", "Merengue",
        "Reggae", "Funk", "Soul", "Blues", "Country", "Punk", "Techno", "House", "Trap", "Pop en inglés",
        "Pop rock", "Folk", "Boleros", "Tango", "Flamenco", "Anime", "Cantautores", "Dembow", "Urbano latino",
        "Música instrumental", "Rock alternativo", "Grupera", "Sierreño", "Ranchera",
    )
    private val moods = listOf(
        "para estudiar", "para entrenar", "para dormir", "para manejar", "para cocinar", "para una fiesta",
        "para relajarse", "para días de lluvia", "para empezar el día", "para llorar", "para enamorarse", "para limpiar la casa",
    )
    private val decades = listOf("de los 70", "de los 80", "de los 90", "de los 2000", "de los 2010")
    private val titles = listOf("Lo mejor de %s", "Descubre %s", "Mix de %s", "%s para hoy", "Esenciales: %s", "Más %s")
    private val queries = listOf("éxitos", "mejores canciones", "nuevas canciones", "clásicos", "mix")

    private fun topics(count: Int): List<Pair<String, String>> {
        // (title, search): genres are most of it, with some moods and decades in between.
        val picks = mutableListOf<Pair<String, String>>()
        genres.shuffled().take(count).forEach { g ->
            picks += titles.random().format(g) to "$g ${queries.random()}"
        }
        moods.random().let { picks += "Música $it" to "música $it" }
        decades.random().let { picks += "Éxitos $it" to "éxitos $it" }
        return picks.shuffled()
    }

    suspend fun sections(): List<Section> = coroutineScope {
        val byTopic = topics(5).map { (title, query) ->
            async(Dispatchers.IO) {
                runCatching {
                    val songs = Core.songs(query).filter { Store.recommended(it) }.take(16)
                    if (songs.size >= 4) Section(title, true, songs.shuffled().map { Item(it, false) }) else null
                }.getOrNull()
            }
        }
        val bySong = Store.recent.shuffled().take(2).map { seed ->
            async(Dispatchers.IO) {
                runCatching {
                    val mix = Core.songInfo(seed.id).mix.filter { Store.recommended(it) }.take(16)
                    if (mix.size >= 4) Section("Porque escuchaste ${seed.title}", true, mix.map { Item(it, false) }) else null
                }.getOrNull()
            }
        }
        (byTopic + bySong).awaitAll().filterNotNull()
    }
}
