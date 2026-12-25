package com.linkedplayer.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.linkedplayer.app.state.AppViewModel
import com.linkedplayer.app.state.LastFmState
import com.linkedplayer.app.ui.parts.ActionRow
import com.linkedplayer.app.ui.parts.PillButton
import com.linkedplayer.app.ui.parts.Secondary
import com.linkedplayer.app.ui.parts.Segments
import com.linkedplayer.app.ui.parts.SettingsCard
import com.linkedplayer.app.ui.parts.SettingsHeader
import com.linkedplayer.app.ui.parts.SettingsNote
import com.linkedplayer.app.ui.parts.SwitchRow
import com.linkedplayer.app.ui.parts.openInBrowser
import com.linkedplayer.shared.ScrobbleChoices

/** Settings → Last.fm: sign-in, scrobbles, play counts and loving favorites. The history import is on the Stats tab. */
@Composable
internal fun LastFmPage(vm: AppViewModel) {
    val lastFm = vm.lastFm
    LaunchedEffect(Unit) { lastFm.refresh() }
    var usePassword by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        when {
            !lastFm.client.isConfigured -> Text(
                "Scrobbling isn't set up in this build. Add your Last.fm API key and secret (see the README), then rebuild the app.",
                color = Secondary, fontSize = 15.sp
            )
            lastFm.user != null -> SignedIn(lastFm)
            lastFm.signInUrl != null -> WaitingForSignIn(lastFm)
            usePassword -> PasswordSignIn(lastFm) { usePassword = false }
            else -> WebSignIn(lastFm) { usePassword = true }
        }
        if (lastFm.busy) CircularProgressIndicator(Modifier.padding(top = 16.dp))
        lastFm.status?.let { Text(it, color = MaterialTheme.colorScheme.primary, fontSize = 15.sp, modifier = Modifier.padding(top = 16.dp)) }
    }

    if (lastFm.user != null) {
        SettingsHeader("Play counts")
        SettingsCard {
            ActionRow(
                "Import play counts from Last.fm",
                "Brings in how many times you've played each song, for Most Played and Recently Played. Run it again any time to update.",
                enabled = !lastFm.busy, onClick = lastFm::importPlayCounts,
            )
        }
        SettingsHeader("When to scrobble")
        SettingsCard { ScrobbleTimingChoices(lastFm) }
    }
    SettingsHeader("Favorites")
    SettingsCard {
        SwitchRow(
            "Love favorites on Last.fm", "Favoriting a song also marks it as loved on your Last.fm profile.",
            lastFm.loveOnLastFm, { lastFm.loveOnLastFm = it }
        )
    }
    SettingsNote("Your whole Last.fm history can be brought into the Stats tab, next to your plays in Linked Player.")
}

@Composable
private fun SmallPrint(text: String, modifier: Modifier = Modifier) = Text(text, modifier, fontSize = 13.sp, color = Secondary)

@Composable
private fun SignedIn(lastFm: LastFmState) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("Scrobbling as ${lastFm.user}", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text("Waiting to send: ${lastFm.pendingScrobbles}", fontSize = 15.sp, color = Secondary)
        }
    }
    Spacer(Modifier.height(16.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PillButton("Send now", Icons.Filled.CloudUpload, Modifier.weight(1f), enabled = !lastFm.busy, onClick = lastFm::sendPendingScrobbles)
        PillButton("Log out", Icons.AutoMirrored.Filled.Logout, Modifier.weight(1f), onClick = lastFm::logout)
    }
    Spacer(Modifier.height(12.dp))
    PillButton("Sync loved tracks and favorites", Icons.Filled.Sync, Modifier.fillMaxWidth(), enabled = !lastFm.busy, onClick = lastFm::syncLovedTracks)
    SmallPrint(
        "Loved tracks on this phone are added to Favorite Songs, and your favorites are loved on Last.fm. Nothing is removed.", Modifier.padding(top = 6.dp)
    )
}

@Composable
private fun ScrobbleTimingChoices(lastFm: LastFmState) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("After playing", fontSize = 15.sp)
        Segments(ScrobbleChoices.PERCENTS, lastFm.scrobblePercent, { "$it%" }) { lastFm.scrobblePercent = it }
        Text("…or after", fontSize = 15.sp)
        Segments(ScrobbleChoices.MINUTES, lastFm.scrobbleMinutes, { if (it == 0) "No limit" else "$it min" }) { lastFm.scrobbleMinutes = it }
        Text("Skip songs this short or shorter", fontSize = 15.sp)
        Segments(ScrobbleChoices.SHORTEST_SEC, lastFm.scrobbleShortest, { if (it % 60 == 0) "${it / 60} min" else "$it s" }) { lastFm.scrobbleShortest = it }
        SmallPrint(ScrobbleChoices.describe(lastFm.scrobblePercent, lastFm.scrobbleMinutes, lastFm.scrobbleShortest))
    }
}

/** While you allow access on the Last.fm website. */
@Composable
private fun WaitingForSignIn(lastFm: LastFmState) {
    val ctx = LocalContext.current
    Text("Waiting for Last.fm…", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(4.dp))
    SmallPrint("Allow access on the Last.fm page. You'll come back here by yourself once it's done.")
    Spacer(Modifier.height(12.dp))
    LinearProgressIndicator(Modifier.fillMaxWidth())
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PillButton("Open again", Icons.AutoMirrored.Filled.OpenInNew, Modifier.weight(1f)) { lastFm.signInUrl?.let { openInBrowser(ctx, it) } }
        PillButton("Cancel", Icons.Filled.Close, Modifier.weight(1f), onClick = lastFm::cancelSignIn)
    }
}

/** Switches between the two ways to sign in. */
@Composable
private fun OtherWay(text: String, onClick: () -> Unit) =
    Text(text, Modifier.padding(top = 10.dp).clickable(onClick = onClick), fontSize = 13.sp, color = MaterialTheme.colorScheme.primary)

@Composable
private fun WebSignIn(lastFm: LastFmState, usePassword: () -> Unit) {
    val ctx = LocalContext.current
    Button(
        onClick = { lastFm.startSignIn { openInBrowser(ctx, it) } },
        enabled = !lastFm.busy, modifier = Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD51007) /* Last.fm's red */, contentColor = Color.White),
    ) { Text("Sign in with Last.fm", fontWeight = FontWeight.SemiBold, fontSize = 16.sp) }
    Spacer(Modifier.height(8.dp))
    SmallPrint("Opens Last.fm in your browser, where you allow Linked Player to scrobble. Your password stays with Last.fm.")
    OtherWay("Sign in with username and password instead", usePassword)
}

@Composable
private fun PasswordSignIn(lastFm: LastFmState, useWebsite: () -> Unit) {
    var user by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text("Username") }, singleLine = true)
    Spacer(Modifier.height(8.dp))
    PasswordField(password) { password = it }
    Spacer(Modifier.height(16.dp))
    PillButton(
        "Log in", Icons.AutoMirrored.Filled.Login, Modifier.fillMaxWidth(), enabled = !lastFm.busy && user.isNotBlank() && password.isNotBlank()
    ) { lastFm.login(user, password); password = "" }
    Spacer(Modifier.height(8.dp))
    SmallPrint("Your password is only sent to Last.fm to sign in. It isn't saved on your phone.")
    OtherWay("Sign in through the Last.fm website instead", useWebsite)
}

@Composable
internal fun PasswordField(password: String, onChange: (String) -> Unit) = OutlinedTextField(
    password, onChange, Modifier.fillMaxWidth(), label = { Text("Password") }, singleLine = true,
    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
)
