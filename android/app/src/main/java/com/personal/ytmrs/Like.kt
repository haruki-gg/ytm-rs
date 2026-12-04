package com.personal.ytmrs

import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The like of [song], always in view (in the player), marked when the account likes it. */
@Composable
fun LikeButton(song: Song, modifier: Modifier = Modifier) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var busy by remember(song.id) { mutableStateOf(false) }
    // Read from the store's state, so it follows likes given from the song's menu too.
    val liked = Store.isLiked(song.id)
    IconButton(
        modifier = modifier,
        enabled = !busy,
        onClick = {
            if (!Account.signedIn()) {
                Toast.makeText(app, "Inicia sesión en Biblioteca para dar me gusta", Toast.LENGTH_LONG).show()
            } else {
                busy = true
                val like = !liked
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { Core.change(if (like) "like" else "unlike", song.id) }
                        Store.setLiked(song, like)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Toast.makeText(app, e.message ?: "No se pudo", Toast.LENGTH_LONG).show()
                    }
                    busy = false
                }
            }
        },
    ) {
        Icon(
            if (liked) Icons.Filled.ThumbUp else Icons.Outlined.ThumbUp,
            if (liked) "Quitar me gusta" else "Me gusta",
            tint = if (liked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
