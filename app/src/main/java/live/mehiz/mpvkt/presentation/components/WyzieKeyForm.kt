package live.mehiz.mpvkt.presentation.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import live.mehiz.mpvkt.R
import live.mehiz.mpvkt.ui.theme.spacing

/**
 * Wyzie Subs key form, used both in Preferences and inside the player's subtitle sheet.
 * One free key covers 1,000 requests a day.
 *
 * Saving an empty value is intentionally allowed so the user can completely remove a stored key.
 */
@Composable
fun WyzieKeyForm(
  key: String,
  onSave: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  var value by remember(key) { mutableStateOf(key) }
  val isConfigured = key.isNotBlank()
  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.smaller),
  ) {
    Text(
      text = if (isConfigured) "Status: API key configured" else "Status: No API key configured",
      style = MaterialTheme.typography.labelMedium,
      color = if (isConfigured) {
        MaterialTheme.colorScheme.primary
      } else {
        MaterialTheme.colorScheme.onSurfaceVariant
      },
    )
    OutlinedTextField(
      value = value,
      onValueChange = { value = it },
      label = { Text(stringResource(R.string.wyzie_key_label)) },
      supportingText = { Text(stringResource(R.string.wyzie_key_supporting)) },
      trailingIcon = {
        if (value.isNotEmpty()) {
          IconButton(onClick = { value = "" }) {
            Icon(Icons.Default.Clear, contentDescription = "Clear API key")
          }
        }
      },
      singleLine = true,
      modifier = Modifier.fillMaxWidth(),
    )
    Row(
      horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.smaller),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Button(onClick = { onSave(value.trim()) }) {
        Text(stringResource(R.string.wyzie_key_save))
      }
      if (isConfigured) {
        OutlinedButton(
          onClick = {
            value = ""
            onSave("")
          },
        ) {
          Text("Remove key")
        }
      }
    }
  }
}
