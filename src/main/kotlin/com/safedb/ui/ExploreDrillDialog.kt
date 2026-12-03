package com.safedb.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.safedb.model.QueryResult
import com.safedb.model.TableRef
import com.safedb.ui.components.PrimaryButton
import com.safedb.ui.components.SecondaryButton
import com.safedb.ui.theme.DialogShape

@Composable
internal fun ExploreDrillDialog(
    result: QueryResult,
    onExport: () -> Unit,
    onDismiss: () -> Unit,
    exporting: Boolean = false,
    tables: List<TableRef> = emptyList(),
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier =
                Modifier.padding(24.dp).fillMaxWidth().widthIn(max = 900.dp).heightIn(max = 600.dp),
            shape = DialogShape,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
            shadowElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Source rows", style = MaterialTheme.typography.titleMedium)
                    val samplePhrase =
                        if (result.truncated) "truncated Explore sample" else "Explore sample"
                    Text(
                        "${result.rowCount} matching row${if (result.rowCount == 1) "" else "s"} from the $samplePhrase",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ResultsTable(
                    result = result.copy(truncated = false),
                    tables = tables,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    SecondaryButton(onClick = onDismiss) { Text("Close") }
                    PrimaryButton(onClick = onExport, enabled = !exporting) { Text("Export rows") }
                }
            }
        }
    }
}
