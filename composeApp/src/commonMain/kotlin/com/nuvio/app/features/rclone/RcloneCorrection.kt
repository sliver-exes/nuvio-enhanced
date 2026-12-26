package com.nuvio.app.features.rclone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.rclone_correct_done
import nuvio.composeapp.generated.resources.rclone_correct_none
import nuvio.composeapp.generated.resources.rclone_correct_search
import nuvio.composeapp.generated.resources.rclone_correct_title
import nuvio.composeapp.generated.resources.rclone_correct_year
import nuvio.composeapp.generated.resources.rclone_not_this
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/** The year typed in the field: four digits, or none. */
internal fun parseCorrectionYear(text: String): Int? =
    text.trim().takeIf { it.length == 4 && it.all(Char::isDigit) }?.toInt()

/** "Not this?" on a cloud file's page: search again with a title and year, pick the right one, and the match is replaced. */
@Composable
internal fun RcloneNotThis(meta: MetaDetails, modifier: Modifier = Modifier) {
    val ref = remember(meta.id) { RcloneItemRef.parse(meta.id) } ?: return
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }, modifier = modifier) { Text(stringResource(Res.string.rclone_not_this)) }
    if (!open) return
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(meta.name) }
    var year by remember { mutableStateOf(meta.releaseInfo?.take(4).orEmpty()) }
    var results by remember { mutableStateOf<List<ArtCandidate>?>(null) }
    var busy by remember { mutableStateOf(false) }
    val name = RclonePaths.name(ref.path)
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(stringResource(Res.string.rclone_not_this)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(Res.string.rclone_correct_title)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = year,
                    onValueChange = { year = it.filter(Char::isDigit).take(4) },
                    label = { Text(stringResource(Res.string.rclone_correct_year)) },
                    singleLine = true,
                    modifier = Modifier.width(120.dp),
                )
                val found = results
                if (found != null && found.isEmpty()) {
                    Text(stringResource(Res.string.rclone_correct_none), style = MaterialTheme.typography.bodySmall)
                }
                found?.forEach { candidate ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable {
                            scope.launch {
                                RcloneArt.correct(ref.remote, ref.path, name, candidate)
                                RcloneTracking.remember(ref.remote, ref.path)
                                open = false
                                MetaDetailsRepository.refreshRclone(meta.id)
                                NuvioToastController.show(getString(Res.string.rclone_correct_done))
                            }
                        }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = listOfNotNull(candidate.title, candidate.year?.toString()).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && title.isNotBlank(),
                onClick = {
                    busy = true
                    scope.launch {
                        results = RcloneArt.search(ref.path, name, title, parseCorrectionYear(year))
                        busy = false
                    }
                },
            ) { Text(stringResource(Res.string.rclone_correct_search)) }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(Res.string.action_cancel)) } },
    )
}
