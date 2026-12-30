package com.example.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.common.Formatters
import com.example.data.database.CompressedArchiveEntity
import com.example.ui.FilesFeedback
import com.example.ui.components.CxEmptyState
import com.example.ui.components.CxHairlineDivider
import com.example.ui.components.CxKeyValueRow
import com.example.ui.components.CxPanel
import com.example.ui.components.CxSectionHeader
import com.example.ui.components.CxStatusBadge
import com.example.ui.components.CxWarningBanner
import com.example.ui.theme.CxError
import com.example.ui.theme.CxErrorContainer
import com.example.ui.theme.CxMonoSmallStyle
import com.example.ui.theme.CxSuccess
import com.example.ui.theme.CxSuccessContainer
import com.example.ui.theme.CxTeal
import com.example.ui.theme.CxTextPrimary
import com.example.ui.theme.CxTextSecondary
import com.example.ui.theme.CxWarning
import com.example.ui.theme.CxWarningContainer
import java.io.File

@Composable
fun FilesScreen(
    archives: List<CompressedArchiveEntity>,
    receivedFiles: List<File>,
    feedback: FilesFeedback,
    onVerifyArchive: (CompressedArchiveEntity, String?) -> Unit,
    onExtractArchive: (CompressedArchiveEntity, String?) -> Unit,
    onDeleteArchive: (CompressedArchiveEntity) -> Unit,
    onShareFile: (File) -> Unit,
    onOpenCompress: () -> Unit,
    onDismissFeedback: () -> Unit
) {
    val context = LocalContext.current
    var passwordPromptTarget by remember { mutableStateOf<Pair<CompressedArchiveEntity, Boolean>?>(null) }
    var promptPassword by remember { mutableStateOf("") }

    passwordPromptTarget?.let { (entity, extract) ->
        AlertDialog(
            onDismissRequest = {
                passwordPromptTarget = null
                promptPassword = ""
            },
            title = { Text(if (extract) "Decrypt & Extract" else "Verify Encrypted Archive") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(entity.displayName, style = MaterialTheme.typography.bodySmall, color = CxTextSecondary)
                    OutlinedTextField(
                        value = promptPassword,
                        onValueChange = { promptPassword = it },
                        label = { Text("Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            dismissButton = {
                OutlinedButton(onClick = {
                    passwordPromptTarget = null
                    promptPassword = ""
                }) { Text("Cancel") }
            },
            confirmButton = {
                Button(onClick = {
                    val pw = promptPassword
                    passwordPromptTarget = null
                    promptPassword = ""
                    if (extract) onExtractArchive(entity, pw) else onVerifyArchive(entity, pw)
                }) { Text(if (extract) "Extract" else "Verify") }
            }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { Spacer(modifier = Modifier.height(4.dp)) }

        feedback.message?.let { msg ->
            item {
                CxWarningBanner(
                    message = msg,
                    icon = if (feedback.isError) Icons.Outlined.Archive else Icons.Outlined.CheckCircle,
                    accent = if (feedback.isError) CxError else CxSuccess,
                    container = if (feedback.isError) CxErrorContainer else CxSuccessContainer
                )
            }
        }

        item { CxSectionHeader("Archives & Optimized Outputs (${archives.size})") }

        if (archives.isEmpty()) {
            item {
                CxEmptyState(
                    icon = Icons.Outlined.Archive,
                    title = "No saved archives",
                    subtitle = "Packed .cxpack files, transcoded videos, and optimized PDFs appear here with SHA-256 verification and extraction controls.",
                    actionLabel = "Go to Compress",
                    onAction = onOpenCompress
                )
            }
        } else {
            items(archives, key = { it.id }) { item ->
                CxPanel(contentPadding = 14) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (item.isEncrypted) {
                                Icon(Icons.Outlined.Lock, contentDescription = "Encrypted", tint = CxTeal, modifier = Modifier.size(16.dp))
                            }
                            Text(
                                text = item.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                color = CxTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        CxStatusBadge(
                            text = Formatters.formatRatio(item.originalSizeBytes, item.outputSizeBytes),
                            tint = if (item.outputSizeBytes <= item.originalSizeBytes) CxSuccess else CxWarning,
                            container = if (item.outputSizeBytes <= item.originalSizeBytes) CxSuccessContainer else CxWarningContainer
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    CxKeyValueRow(
                        label = "Size",
                        value = "${Formatters.formatBytes(item.originalSizeBytes)} → ${Formatters.formatBytes(item.outputSizeBytes)}"
                    )
                    CxKeyValueRow("Mode", item.mode)
                    Text(
                        text = "SHA-256: ${Formatters.shortHash(item.sha256Hex, 20)}…",
                        style = CxMonoSmallStyle,
                        color = CxTextSecondary
                    )
                    if (item.dedupHits > 0) {
                        Text(
                            text = "Dedup saved ${Formatters.formatBytes(item.dedupSavedBytes)} (${item.dedupHits} hits)",
                            style = CxMonoSmallStyle,
                            color = CxTeal
                        )
                    }
                    CxHairlineDivider(modifier = Modifier.padding(vertical = 8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row {
                            IconButton(
                                onClick = {
                                    if (item.isEncrypted) passwordPromptTarget = item to false
                                    else onVerifyArchive(item, null)
                                },
                                modifier = Modifier.testTag("verify_archive_button")
                            ) {
                                Icon(Icons.Outlined.VerifiedUser, contentDescription = "Verify integrity", tint = CxTeal)
                            }
                            if (item.filePath.endsWith(".cxpack", ignoreCase = true)) {
                                IconButton(
                                    onClick = {
                                        if (item.isEncrypted) passwordPromptTarget = item to true
                                        else onExtractArchive(item, null)
                                    },
                                    modifier = Modifier.testTag("extract_archive_button")
                                ) {
                                    Icon(Icons.Outlined.Unarchive, contentDescription = "Extract archive", tint = CxTextPrimary)
                                }
                            }
                            IconButton(
                                onClick = {
                                    val file = File(item.filePath)
                                    if (file.exists()) onShareFile(file)
                                }
                            ) {
                                Icon(Icons.Outlined.Share, contentDescription = "Share file", tint = CxTextPrimary)
                            }
                        }
                        IconButton(onClick = { onDeleteArchive(item) }) {
                            Icon(Icons.Outlined.Delete, contentDescription = "Delete archive", tint = CxError)
                        }
                    }
                }
            }
        }

        item { CxSectionHeader("Extracted & Received Files (${receivedFiles.size})") }

        if (receivedFiles.isEmpty()) {
            item {
                CxPanel(contentPadding = 14) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = null, tint = CxTextSecondary, modifier = Modifier.size(20.dp))
                        Text(
                            text = "No extracted or received files yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = CxTextSecondary
                        )
                    }
                }
            }
        } else {
            items(receivedFiles, key = { it.absolutePath }) { file ->
                CxPanel(contentPadding = 12) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(file.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(Formatters.formatBytes(file.length()), style = CxMonoSmallStyle, color = CxTextSecondary)
                        }
                        IconButton(onClick = { onShareFile(file) }) {
                            Icon(Icons.Outlined.Share, contentDescription = "Share received file", tint = CxTeal)
                        }
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}
