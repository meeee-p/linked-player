package com.linkedplayer.app.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A username and a password that a password manager (1Password) can fill in. When the fields go away because
 * signing in worked, it offers to save a new login; [worked] says so. So don't empty [password] before that:
 * it would save the empty one.
 */
@Composable
internal fun LoginFields(user: String, onUser: (String) -> Unit, password: String, onPassword: (String) -> Unit, gap: Dp = 0.dp, worked: () -> Boolean) {
    val autofill = LocalAutofillManager.current
    OutlinedTextField(
        user, onUser, Modifier.fillMaxWidth().then(WhenGone { if (!worked()) autofill?.cancel() }).semantics { contentType = ContentType.Username }, label = { Text("Username") }, singleLine = true,
    )
    Spacer(Modifier.height(gap))
    OutlinedTextField(
        password, onPassword, Modifier.fillMaxWidth().semantics { contentType = ContentType.Password }, label = { Text("Password") }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
    )
}

/**
 * Does [action] while the field is being taken off the screen. Compose tells Android to save a login as soon as its last
 * field is gone, also when you only left the page, and a DisposableEffect runs after that: too late to stop it.
 */
private class WhenGone(val action: () -> Unit) : ModifierNodeElement<WhenGone.Node>() {
    class Node(var action: () -> Unit) : Modifier.Node() { override fun onDetach() = action() }
    override fun create() = Node(action)
    override fun update(node: Node) { node.action = action }
    override fun InspectorInfo.inspectableProperties() { name = "whenGone" }
    override fun equals(other: Any?) = other is WhenGone && other.action === action
    override fun hashCode() = action.hashCode()
}
