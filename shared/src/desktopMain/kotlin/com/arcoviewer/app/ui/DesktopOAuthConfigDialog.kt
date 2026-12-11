package com.arcoviewer.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * First-time Desktop OAuth setup dialog allowing the user to import their Google Cloud Console
 * Desktop OAuth JSON (`client_secret_*.json`) or paste it directly.
 */
@Composable
fun DesktopOAuthConfigDialog(
    configPath: String,
    initialError: String?,
    onPickJsonFile: () -> String?,
    onSaveJson: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var rawJson by remember { mutableStateOf("") }
    var errorMsg by remember(initialError) { mutableStateOf(initialError) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF1E1E24),
        titleContentColor = Color(0xFFF4F4F5),
        textContentColor = Color(0xFFD4D4D8),
        title = { Text("Configurar Google Drive (Escritorio)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "En escritorio, Google Drive usa una credencial OAuth 2.0 de tipo \"Aplicación de escritorio\" " +
                        "de tu proyecto en Google Cloud Console (el mismo que usas en Android).",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = "Se guardará en: $configPath",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFA1A1AA),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val loaded = onPickJsonFile()
                            if (!loaded.isNullOrBlank()) {
                                rawJson = loaded
                                errorMsg = null
                            }
                        },
                    ) {
                        Text("Importar client_secret.json")
                    }
                }
                OutlinedTextField(
                    value = rawJson,
                    onValueChange = {
                        rawJson = it
                        errorMsg = null
                    },
                    label = { Text("Pega el JSON OAuth aquí") },
                    placeholder = { Text("""{"installed":{"client_id":"...","client_secret":"..."}}""") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 96.dp, max = 180.dp),
                    maxLines = 6,
                )
                if (!errorMsg.isNullOrBlank()) {
                    Text(
                        text = errorMsg!!,
                        color = Color(0xFFFCA5A5),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (rawJson.isBlank()) {
                        errorMsg = "Importa o pega el JSON OAuth antes de continuar."
                    } else {
                        onSaveJson(rawJson)
                    }
                },
            ) {
                Text("Guardar y conectar")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar")
            }
        },
    )
}
