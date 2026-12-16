package org.diary.college

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.UUID

@Composable
fun ContactsScreen(model: DiaryModel, openDirect: (String, String) -> Unit, openGroup: (String) -> Unit) {
    var rooms by rememberSaveable { mutableStateOf(false) }
    var group by rememberSaveable { mutableStateOf("") }
    val groups = model.rows("groups").sortedBy { it.groupTitle() }
    val studentGroups = model.rows("students").associate { it.text("account_id") to it.text("group_id") }
    val contacts = model.contacts.filter { group.isEmpty() || studentGroups[it.id()] == group }
        .sortedWith(compareBy({ model.group(studentGroups[it.id()].orEmpty()) }, { it.text("name") }))
    LaunchedEffect(model.online) { if (model.online) model.loadContacts() }
    Feed {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !rooms, onClick = { rooms = false }, label = { Text(stringResource(R.string.direct_chats)) })
                FilterChip(selected = rooms, onClick = { rooms = true }, label = { Text(stringResource(R.string.group_chats)) })
            }
            if (!rooms && model.teacher) Picker(stringResource(R.string.group), group,
                listOf("" to stringResource(R.string.all)) + groups.map { it.id() to it.groupTitle() }, { group = it })
        }
        if (rooms) {
            if (groups.isEmpty()) item { Empty() }
            items(groups, key = { it.id() }) { room ->
                MessageListRow(room.groupTitle(), stringResource(R.string.group_room)) { openGroup(room.id()) }
            }
        } else {
            if (contacts.isEmpty()) item { Empty() }
            items(contacts, key = { it.id() }) { contact ->
                MessageListRow(contact.text("name"), model.group(studentGroups[contact.id()].orEmpty()),
                    enabled = model.online) {
                    model.openChat(contact.id()) { openDirect(it, contact.id()) }
                }
            }
        }
    }
}

@Composable
private fun MessageListRow(title: String, subtitle: String, enabled: Boolean = true, onClick: () -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                modifier = Modifier.size(42.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(title.firstOrNull()?.uppercase() ?: "•", style = MaterialTheme.typography.titleMedium)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) {
                    Text(subtitle, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f), thickness = .5.dp)
    }
}

@Composable
fun ConversationScreen(model: DiaryModel, thread: ChatThread, contact: String = "") {
    var text by rememberSaveable(thread.id) { mutableStateOf("") }
    var pendingId by rememberSaveable(thread.id) { mutableStateOf(UUID.randomUUID().toString()) }
    var attachment by rememberSaveable(thread.id) { mutableStateOf<String?>(null) }
    var attachmentName by rememberSaveable(thread.id) { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val uriHandler = LocalUriHandler.current
    val selectDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            attachment = uri.toString()
            attachmentName = runCatching { model.documentName(uri) }.getOrDefault("")
            pendingId = UUID.randomUUID().toString()
        }
    }
    DisposableEffect(thread, model.online) {
        val jobs = if (model.online) model.watchChat(thread) else emptyList()
        onDispose { jobs.forEach { it.cancel() } }
    }
    LaunchedEffect(model.messages.size) {
        if (model.messages.isNotEmpty()) list.scrollToItem(model.messages.lastIndex)
    }
    Column(Modifier.fillMaxSize().imePadding().padding(start = 12.dp, end = 12.dp, bottom = 12.dp,
        top = LocalDiaryTopInset.current + 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val title = if (thread.group) model.group(thread.id)
        else model.contacts.firstOrNull { it.id() == contact }?.text("name").orEmpty()
        if (title.isNotBlank()) SectionTitle(title)
        LazyColumn(Modifier.weight(1f), state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(model.messages, key = { it.id() }) { message ->
                val mine = message.text("sender_id") == model.userId
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                    Surface(color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                        shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth(.8f)) {
                        Column(Modifier.padding(12.dp)) {
                            val sender = message.optJSONObject("profiles")?.text("name").orEmpty()
                            if (thread.group && !mine && sender.isNotBlank()) Text(sender, style = MaterialTheme.typography.labelLarge)
                            if (message.text("body").isNotBlank()) Text(message.text("body"))
                            val path = message.text("file_path")
                            if (path.isNotBlank()) TextButton(onClick = {
                                model.openDocument(path) { url -> runCatching { uriHandler.openUri(url) } }
                            }) { Text(message.text("file_name")) }
                            Text(displayTime(message.text("sent_at")), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
        if (attachment != null) {
            InputChip(selected = true, onClick = {
                attachment = null
                attachmentName = ""
                pendingId = UUID.randomUUID().toString()
            }, enabled = !sending, label = { Text(attachmentName.ifBlank { stringResource(R.string.attach_document) }) },
                trailingIcon = { Icon(Icons.Default.Close, stringResource(R.string.cancel)) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(enabled = model.online && !sending, onClick = {
                selectDocument.launch(arrayOf("application/pdf", "text/plain", "image/png", "image/jpeg",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation"))
            }) { Icon(Icons.Default.AttachFile, stringResource(R.string.attach_document)) }
            DiaryField(text, { text = it.take(4000); pendingId = UUID.randomUUID().toString() },
                modifier = Modifier.weight(1f), label = { Text(stringResource(R.string.message)) }, maxLines = 4,
                enabled = !sending && model.online)
            IconButton(enabled = model.online && !sending && (text.isNotBlank() || attachment != null), onClick = {
                sending = true
                model.sendMessage(thread, pendingId, text, attachment?.let(Uri::parse)) {
                    text = ""
                    attachment = null
                    attachmentName = ""
                    pendingId = UUID.randomUUID().toString()
                }.invokeOnCompletion { sending = false }
            }) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.send)) }
        }
    }
}
