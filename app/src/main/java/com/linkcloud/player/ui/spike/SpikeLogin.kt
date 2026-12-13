package com.linkcloud.player.ui.spike

// Phase 0 test screen: a bare login so the player spike can get a stream URL.
// Replaced by the real login (saved session, silent re-login) in Phase 1.

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.linkcloud.player.core.log.AppLog
import com.linkcloud.player.data.api.ApiClient
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SpikeLoginViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val api: ApiClient,
) : ViewModel() {
    // Server and email are remembered for convenience; the password is not (Phase 1 stores it securely).
    private val prefs = context.getSharedPreferences("spike", Context.MODE_PRIVATE)

    var server by mutableStateOf(prefs.getString("server", "") ?: "")
    var email by mutableStateOf(prefs.getString("email", "") ?: "")
    var password by mutableStateOf("")
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun login(onSuccess: () -> Unit) {
        if (busy) return
        busy = true
        error = null
        viewModelScope.launch {
            try {
                api.login(server, email, password)
                prefs.edit().putString("server", server.trim()).putString("email", email.trim()).apply()
                AppLog.write("app.log", "signed in")
                onSuccess()
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
                AppLog.write("app.log", "sign-in failed: $error")
            } finally {
                busy = false
            }
        }
    }
}

@Composable
fun SpikeLoginScreen(onSignedIn: () -> Unit, vm: SpikeLoginViewModel = hiltViewModel()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val fieldModifier = Modifier.fillMaxWidth().widthIn(max = 480.dp)
        Text("Link Cloud Player", style = MaterialTheme.typography.headlineMedium)
        Text("Phase 0 test build", color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = vm.server, onValueChange = { vm.server = it }, label = { Text("Server address") },
            placeholder = { Text("https://example.com") }, singleLine = true, modifier = fieldModifier,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
        )
        OutlinedTextField(
            value = vm.email, onValueChange = { vm.email = it }, label = { Text("Email") },
            singleLine = true, modifier = fieldModifier,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
        )
        OutlinedTextField(
            value = vm.password, onValueChange = { vm.password = it }, label = { Text("Password") },
            singleLine = true, modifier = fieldModifier, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        )
        vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(
            onClick = { vm.login(onSignedIn) },
            enabled = !vm.busy && vm.server.isNotBlank() && vm.email.isNotBlank() && vm.password.isNotEmpty(),
            modifier = fieldModifier,
        ) {
            if (vm.busy) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(2.dp))
            else Text("Sign in")
        }
    }
}
