package com.personal.ytmrs

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** Tells the library that its playlists changed and must be read again. */
object LibraryEvents {
    var version by mutableIntStateOf(0)
        private set

    fun bump() {
        version++
    }
}

/** Asks for a playlist's name: a new one, or with [initial], the one to rename. */
@Composable
fun NewPlaylistDialog(
    onDismiss: () -> Unit,
    heading: String = "Nueva playlist",
    initial: String = "",
    action: String = "Crear",
    onCreate: (String) -> Unit,
) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(heading) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                placeholder = { Text("Nombre") },
            )
        },
        confirmButton = { TextButton(onClick = { onCreate(name.trim()) }, enabled = name.isNotBlank()) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
