package com.bitcoinwallet.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import com.bitcoinwallet.app.MainViewModel

/**
 * Full-screen lock shown when the app-level PIN/password is enabled and locked.
 * Everything else in the app stays hidden until the correct secret is entered.
 */
@Composable
fun LockScreen(vm: MainViewModel) {
    val isPin = vm.appLock.value.type == "pin"
    var value by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var retryAfterMs by remember { mutableStateOf(vm.appLockRetryAfterMs()) }

    LaunchedEffect(retryAfterMs) {
        while (retryAfterMs > 0L) {
            delay(1_000L)
            retryAfterMs = vm.appLockRetryAfterMs()
        }
    }

    fun submit() {
        if (retryAfterMs > 0L) {
            error = true
            value = ""
            return
        }
        if (!vm.unlockApp(value)) {
            error = true
            value = ""
            retryAfterMs = vm.appLockRetryAfterMs()
        }
    }

    val errorText = if (retryAfterMs > 0L) {
        "Too many attempts. Try again in ${(retryAfterMs + 999L) / 1_000L} seconds."
    } else if (isPin) {
        "Wrong PIN — try again"
    } else {
        "Wrong password — try again"
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(0.35f))
        Text("🔒", style = MaterialTheme.typography.displayMedium)
        Spacer(Modifier.height(12.dp))
        Text("Forest wallet is locked", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            if (isPin) "Enter your PIN to continue" else "Enter your password to continue",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))

        if (isPin) {
            // Dots for entered digits
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                repeat(value.length.coerceAtMost(8)) {
                    Box(
                        Modifier
                            .size(12.dp)
                            .background(MaterialTheme.colorScheme.primary, CircleShape),
                    )
                }
                repeat((8 - value.length.coerceAtMost(8)).coerceAtLeast(0)) {
                    Box(
                        Modifier
                            .size(12.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
                    )
                }
            }
            if (value.length > 8) {
                Spacer(Modifier.height(6.dp))
                Text("${value.length} digits entered", style = MaterialTheme.typography.labelSmall)
            }
            if (error) {
                Spacer(Modifier.height(10.dp))
                Text(errorText, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(20.dp))
            val keys = listOf(
                listOf("1", "2", "3"),
                listOf("4", "5", "6"),
                listOf("7", "8", "9"),
                listOf("", "0", "⌫"),
            )
            keys.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                    row.forEach { k ->
                        if (k.isEmpty()) {
                            Spacer(Modifier.size(72.dp))
                        } else {
                            Box(
                                Modifier
                                    .size(72.dp)
                                    .background(
                                        if (k == "⌫") MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
                                        CircleShape,
                                    )
                                    .clickable {
                                        when (k) {
                                            "⌫" -> { value = value.dropLast(1); error = false }
                                            else -> { value += k; error = false }
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(k, style = MaterialTheme.typography.titleLarge)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
            Button(
                onClick = { submit() },
                enabled = value.isNotEmpty() && retryAfterMs == 0L,
                modifier = Modifier.fillMaxWidth().height(50.dp),
            ) {
                Text("Unlock", fontWeight = FontWeight.SemiBold)
            }
        } else {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it; error = false },
                label = { Text("Password") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                isError = error,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            if (error) {
                Spacer(Modifier.height(6.dp))
                Text(errorText, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.height(16.dp))
            Button(onClick = { submit() }, enabled = retryAfterMs == 0L, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Text("Unlock", fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.weight(0.5f))
    }
}
