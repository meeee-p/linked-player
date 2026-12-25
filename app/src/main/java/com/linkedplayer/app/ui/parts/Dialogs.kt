package com.linkedplayer.app.ui.parts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.linkedplayer.app.library.Playlist
import com.linkedplayer.app.ui.library.LibraryPage

/** A dialog to fill something in: [confirm] or Cancel, under a [content] that scrolls when it's long. */
@Composable
internal fun FormDialog(title: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit, enabled: Boolean = true, content: @Composable ColumnScope.() -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Column(Modifier.verticalScroll(rememberScrollState()), content = content) },
    confirmButton = { RedTextButton(confirm, enabled, onClick = onConfirm) },
    dismissButton = { RedTextButton("Cancel", onClick = onDismiss) },
)

/** A dialog to read or change things in as you go: only Done. */
@Composable
internal fun DoneDialog(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Column(Modifier.verticalScroll(rememberScrollState()), content = content) },
    confirmButton = { RedTextButton("Done", onClick = onDismiss) },
)

/** A dialog as big as the screen. */
@Composable
internal fun FullDialog(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding(), content = content)
        }
    }

/** The top of a [FullDialog]: its [title], and the button that closes it. */
@Composable
internal fun FullDialogTitle(title: String, close: String, onDismiss: () -> Unit) =
    Row(Modifier.fillMaxWidth().height(52.dp).padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        RedTextButton(close, onClick = onDismiss)
    }

/** Asks before doing something that can't be taken back easily: [confirm] or Cancel. */
@Composable
internal fun ConfirmDialog(title: String, text: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { RedTextButton(confirm) { onDismiss(); onConfirm() } },
    dismissButton = { RedTextButton("Cancel", onClick = onDismiss) },
)

/** Asks for a name, [start] being what it's called now; [note] explains what it's for. */
@Composable
internal fun NameDialog(title: String, confirm: String, hint: String, start: String = "", note: String? = null, onDismiss: () -> Unit, onName: (String) -> Unit) {
    var name by remember { mutableStateOf(start) }
    FormDialog(title, confirm, onDismiss, { onDismiss(); onName(name) }, enabled = name.isNotBlank()) {
        if (note != null) Text(note, Modifier.padding(bottom = 8.dp), fontSize = 14.sp, color = Secondary)
        OutlinedTextField(name, { name = it }, placeholder = { Text(hint) }, singleLine = true)
    }
}

/** Asks for a new playlist's name, then opens its page. */
@Composable
internal fun NewPlaylistDialog(page: LibraryPage, onDismiss: () -> Unit) =
    NameDialog("New playlist", "Create", "Road trip", onDismiss = onDismiss) { page.open("playlist/" + page.vm.lists.createPlaylist(it)) }

@Composable
internal fun AddToPlaylistDialog(playlists: List<Playlist>, onPick: (id: String) -> Unit, onCreate: (name: String) -> Unit, onDismiss: () -> Unit) {
    var newName by remember { mutableStateOf("") }
    FormDialog("Add to playlist", "Create", onDismiss, { onCreate(newName) }, enabled = newName.isNotBlank()) {
        playlists.forEach { p ->
            Text(p.name, Modifier.fillMaxWidth().clickable { onPick(p.id) }.padding(vertical = 12.dp), fontSize = 17.sp)
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(newName, { newName = it }, Modifier.fillMaxWidth(), placeholder = { Text("New playlist name") }, singleLine = true)
    }
}
