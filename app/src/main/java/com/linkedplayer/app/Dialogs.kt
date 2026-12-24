package com.linkedplayer.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Asks before doing something that can't be taken back easily: [confirm] or Cancel. */
@Composable
internal fun ConfirmDialog(title: String, text: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { RedTextButton(confirm) { onDismiss(); onConfirm() } },
    dismissButton = { RedTextButton("Cancel", onClick = onDismiss) },
)

/** Asks for a new playlist's name, then opens its page. */
@Composable
internal fun NewPlaylistDialog(page: LibraryPage, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New playlist") },
        text = { OutlinedTextField(name, { name = it }, placeholder = { Text("Road trip") }, singleLine = true) },
        confirmButton = { RedTextButton("Create", enabled = name.isNotBlank()) { onDismiss(); page.open("playlist/" + page.vm.createPlaylist(name)) } },
        dismissButton = { RedTextButton("Cancel", onClick = onDismiss) },
    )
}

@Composable
internal fun AddToPlaylistDialog(playlists: List<Playlist>, onPick: (id: String) -> Unit, onCreate: (name: String) -> Unit, onDismiss: () -> Unit) {
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to playlist") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                playlists.forEach { p ->
                    Text(p.name, Modifier.fillMaxWidth().clickable { onPick(p.id) }.padding(vertical = 12.dp), fontSize = 17.sp)
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(newName, { newName = it }, Modifier.fillMaxWidth(), placeholder = { Text("New playlist name") }, singleLine = true)
            }
        },
        confirmButton = { RedTextButton("Create", enabled = newName.isNotBlank()) { onCreate(newName) } },
        dismissButton = { RedTextButton("Cancel", onClick = onDismiss) },
    )
}
