/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Pagaska Bridge slice 2: the mapping starts from header inference
 * (PlaylistImportParser.inferCsvColumnMapping), so Pagaska's own CSV
 * export and common service exports map themselves; the user only fixes
 * what inference could not decide. Preview rows are shown as rows, and
 * an invalid mapping (same column twice) cannot be confirmed.
 */

package com.metrolist.music.ui.menu

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.metrolist.music.R
import com.metrolist.music.ui.component.PagaskaFilledButton
import com.metrolist.music.ui.component.PagaskaOutlinedButton
import com.metrolist.music.ui.theme.NeoBrutalismMetrics
import com.metrolist.music.ui.theme.NeoBrutalismPalette
import com.metrolist.music.ui.theme.neoCheckboxColors
import com.metrolist.music.ui.theme.neoChip
import com.metrolist.music.ui.theme.neoClickable
import com.metrolist.music.ui.theme.neoDialog
import com.metrolist.music.utils.BridgeCsvPreview
import com.metrolist.music.utils.CsvColumnMapping
import com.metrolist.music.utils.PlaylistImportParser

@Composable
fun CsvColumnMappingDialog(
    isVisible: Boolean,
    preview: BridgeCsvPreview,
    onDismiss: () -> Unit,
    onConfirm: (CsvColumnMapping, Boolean) -> Unit,
) {
    if (!isVisible) return

    var titleColumnIndex by remember(preview) { mutableIntStateOf(preview.mapping.titleColumn) }
    var artistColumnIndex by remember(preview) { mutableIntStateOf(preview.mapping.artistColumn) }
    var albumColumnIndex by remember(preview) { mutableIntStateOf(preview.mapping.albumColumn) }
    var urlColumnIndex by remember(preview) { mutableIntStateOf(preview.mapping.urlColumn) }
    var hasHeader by remember(preview) { mutableStateOf(preview.hasHeader) }

    val selectedColumns = setOf(titleColumnIndex, artistColumnIndex, albumColumnIndex, urlColumnIndex)
    val mapping = preview.mapping.copy(
        titleColumn = titleColumnIndex,
        artistColumn = artistColumnIndex,
        albumColumn = albumColumnIndex,
        urlColumn = urlColumnIndex,
        // Inferred duration/ISRC columns have no selector; if the user
        // repurposes one of those columns, drop the inference instead of
        // blocking Continue with no way to fix it.
        durationColumn = preview.mapping.durationColumn.takeIf { it !in selectedColumns } ?: -1,
        isrcColumn = preview.mapping.isrcColumn.takeIf { it !in selectedColumns } ?: -1,
    )
    val mappingValid = PlaylistImportParser.isValidCsvColumnMapping(mapping, preview.columnCount)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .neoDialog()
                .padding(24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.map_csv_columns),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )

            if (preview.previewRows.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(NeoBrutalismMetrics.Corner))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(
                            R.string.pagaska_bridge_csv_preview_rows,
                            preview.dataRowCount +
                                (if (preview.hasHeader) 1 else 0) -
                                (if (hasHeader) 1 else 0),
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // Rows as rows (the old preview transposed them, which
                    // made column choices impossible to sanity-check).
                    Column(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        preview.previewRows.forEachIndexed { rowIndex, row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                repeat(preview.columnCount) { colIndex ->
                                    Box(
                                        modifier = Modifier
                                            .width(120.dp)
                                            .clip(RoundedCornerShape(NeoBrutalismMetrics.Corner))
                                            .background(
                                                when {
                                                    rowIndex == 0 && hasHeader ->
                                                        MaterialTheme.colorScheme.primaryContainer
                                                    colIndex == titleColumnIndex ->
                                                        MaterialTheme.colorScheme.secondaryContainer
                                                    colIndex == artistColumnIndex ->
                                                        MaterialTheme.colorScheme.tertiaryContainer
                                                    colIndex == urlColumnIndex && urlColumnIndex >= 0 ->
                                                        MaterialTheme.colorScheme.tertiaryContainer
                                                    else -> MaterialTheme.colorScheme.background
                                                },
                                            )
                                            .padding(6.dp),
                                    ) {
                                        Text(
                                            text = row.getOrNull(colIndex).orEmpty().take(40),
                                            style = MaterialTheme.typography.labelSmall,
                                            // Accent containers (yellow/lime/pink)
                                            // need Ink text in both themes; the
                                            // old onSurface was cream on yellow
                                            // in dark theme (1.17-1.58:1).
                                            color = if (
                                                (rowIndex == 0 && hasHeader) ||
                                                colIndex == titleColumnIndex ||
                                                colIndex == artistColumnIndex ||
                                                (colIndex == urlColumnIndex && urlColumnIndex >= 0)
                                            ) {
                                                NeoBrutalismPalette.Ink
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            fontFamily = FontFamily.Monospace,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(
                    checked = hasHeader,
                    onCheckedChange = { hasHeader = it },
                    colors = neoCheckboxColors(),
                )
                Text(
                    text = stringResource(R.string.first_row_is_header),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            ColumnSelector(
                label = stringResource(R.string.song_title_column),
                selectedIndex = titleColumnIndex,
                maxColumns = preview.columnCount,
                onSelected = { titleColumnIndex = it },
            )
            ColumnSelector(
                label = stringResource(R.string.artist_name_column),
                selectedIndex = artistColumnIndex,
                maxColumns = preview.columnCount,
                allowNone = true,
                onSelected = { artistColumnIndex = it },
            )
            ColumnSelector(
                label = stringResource(R.string.pagaska_bridge_album_column),
                selectedIndex = albumColumnIndex,
                maxColumns = preview.columnCount,
                allowNone = true,
                onSelected = { albumColumnIndex = it },
            )
            ColumnSelector(
                label = stringResource(R.string.youtube_url_column),
                selectedIndex = urlColumnIndex,
                maxColumns = preview.columnCount,
                allowNone = true,
                onSelected = { urlColumnIndex = it },
            )

            if (!mappingValid) {
                Text(
                    text = stringResource(R.string.pagaska_bridge_csv_mapping_invalid),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                PagaskaOutlinedButton(onClick = onDismiss) {
                    Text(stringResource(R.string.cancel))
                }
                PagaskaFilledButton(
                    enabled = mappingValid,
                    onClick = { onConfirm(mapping, hasHeader) },
                ) {
                    Text(stringResource(R.string.continue_action))
                }
            }
        }
    }
}

@Composable
private fun ColumnSelector(
    label: String,
    selectedIndex: Int,
    maxColumns: Int,
    allowNone: Boolean = false,
    onSelected: (Int) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (allowNone) {
                CsvColumnChip(
                    label = stringResource(R.string.none),
                    selected = selectedIndex == -1,
                    onClick = { onSelected(-1) },
                )
            }
            repeat(maxColumns) { index ->
                CsvColumnChip(
                    label = stringResource(R.string.column_label, index + 1),
                    selected = selectedIndex == index,
                    onClick = { onSelected(index) },
                )
            }
        }
    }
}


/** Column choice chip: yellow Neo chip when selected, panel otherwise. */
@Composable
private fun CsvColumnChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .height(36.dp)
            .neoChip(selected = selected, interactionSource = interactionSource)
            .neoClickable(interactionSource = interactionSource, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) {
                NeoBrutalismPalette.Ink
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
    }
}
