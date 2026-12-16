package org.diary.college

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

@Composable
internal fun PasswordFields(model: DiaryModel, done: () -> Unit = {}) {
    var current by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    val valid = new.length in 12..64 && new.encodeToByteArray().size <= 72
    val matches = confirmation == new
    val enabled = !model.changingPassword && !model.busy
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PasswordInput(current, { current = it }, if (model.mustChangePassword)
            R.string.temporary_password else R.string.current_password, enabled)
        PasswordInput(new, { new = it }, R.string.new_password, enabled)
        PasswordInput(confirmation, { confirmation = it }, R.string.confirm_password, enabled)
        Text(stringResource(R.string.password_length), style = MaterialTheme.typography.bodySmall)
        if (confirmation.isNotEmpty() && !matches) {
            Text(stringResource(R.string.password_no_match), color = MaterialTheme.colorScheme.error)
        }
        model.passwordError?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        Button(onClick = { model.changePassword(current, new, done) },
            enabled = enabled && current.isNotEmpty() && current != new && valid && matches) {
            Text(stringResource(R.string.save))
        }
    }
}

@Composable
private fun PasswordInput(value: String, change: (String) -> Unit, label: Int, enabled: Boolean) {
    DiaryField(value, change, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(label)) },
        singleLine = true, enabled = enabled, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation())
}
