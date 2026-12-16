package org.diary.college

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

private val COLLEGE_ZONE = ZoneId.of("Asia/Bishkek")
private val timeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", java.util.Locale.ROOT)

@Composable
fun displayTime(date: String): String {
    val locale = LocalConfiguration.current.locales[0]
    return runCatching {
        val format = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale)
        Instant.parse(date).atZone(COLLEGE_ZONE).format(format)
    }.getOrDefault(date)
}

private fun editableTime(date: String): String = runCatching {
    Instant.parse(date).atZone(COLLEGE_ZONE).format(timeFormat)
}.getOrDefault(date)

private fun DiaryModel.rows(table: String) = tables[table].orEmpty()
private fun DiaryModel.row(table: String, id: String) = rows(table).firstOrNull { it.id() == id }
private fun DiaryModel.assignment(lesson: JSONObject) = row("assignments", lesson.text("assignment_id"))
private fun DiaryModel.timetable() = rows("lessons").filter { !teacher || assignment(it)?.text("teacher_id") == userId }
private fun JSONObject.groupTitle() = text("title").ifBlank { text("code") }
private fun DiaryModel.group(id: String) = row("groups", id)?.groupTitle().orEmpty()

@Composable
private fun DiaryModel.subject(assignment: JSONObject?): String {
    val subject = row("subjects", assignment?.text("subject_id").orEmpty())
    val language = LocalConfiguration.current.locales[0].language
    return subject?.text("name_$language")?.ifBlank { subject.text("name_en") }.orEmpty()
}

@Composable
private fun Empty() {
    Text(stringResource(R.string.empty), color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 18.dp))
}

@Composable
private fun CardRow(title: String, detail: String = "", click: (() -> Unit)? = null,
                    actions: @Composable RowScope.() -> Unit = {}) {
    val modifier = Modifier.fillMaxWidth().then(if (click != null) Modifier.clickable(onClick = click) else Modifier)
    Card(modifier, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            actions()
        }
    }
}

@Composable
private fun Feed(content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp,
        top = LocalDiaryTopInset.current + 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
fun Dashboard(model: DiaryModel, open: (String) -> Unit) {
    val lessons = model.timetable()
    val upcoming = lessons.filter { runCatching { Instant.parse(it.text("ends_at")).isAfter(Instant.now()) }.getOrDefault(false) }.take(5)
    Feed {
        item {
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(model.profile?.text("name").orEmpty(), style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold)
                    Text(stringResource(if (model.teacher) R.string.teacher else R.string.student))
                }
            }
        }
        item { SectionTitle(stringResource(R.string.upcoming)) }
        if (upcoming.isEmpty()) item { Empty() }
        items(upcoming, key = { it.id() }) { lesson ->
            LessonCard(model, lesson, { open(lesson.id()) })
        }
    }
}

@Composable
private fun LessonCard(model: DiaryModel, lesson: JSONObject, open: () -> Unit, edit: (() -> Unit)? = null) {
    val assignment = model.assignment(lesson)
    val room = lesson.text("room")
    val details = listOf(displayTime(lesson.text("starts_at")), model.group(lesson.text("group_id")),
        assignment?.optJSONObject("profiles")?.text("name").orEmpty(),
        if (room.isBlank()) "" else "${stringResource(R.string.room)} $room").filter(String::isNotBlank).joinToString(" · ")
    CardRow(model.subject(assignment), details, open) {
        if (edit != null) IconButton(onClick = edit) {
            Icon(Icons.Default.Edit, stringResource(R.string.edit))
        }
    }
}

@Composable
fun ScheduleScreen(model: DiaryModel, open: (String) -> Unit) {
    val own = model.rows("assignments").filter { it.text("teacher_id") == model.userId }
    val lessons = model.timetable()
    var edit by remember { mutableStateOf<JSONObject?>(null) }
    var adding by remember { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf("") }
    val shown = lessons.filter { selected.isEmpty() || it.text("group_id") == selected }
    Feed {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Picker(stringResource(R.string.group), selected,
                    listOf("" to stringResource(R.string.all)) + model.rows("groups").map { it.id() to it.groupTitle() },
                    { selected = it }, Modifier.weight(1f))
                if (model.teacher && own.isNotEmpty()) IconButton(onClick = { adding = true }, enabled = model.online) {
                    Icon(Icons.Default.Add, stringResource(R.string.add))
                }
            }
        }
        if (shown.isEmpty()) item { Empty() }
        items(shown, key = { it.id() }) { lesson ->
            val canEdit = model.online && own.any { it.id() == lesson.text("assignment_id") }
            LessonCard(model, lesson, { open(lesson.id()) }, if (canEdit) ({ edit = lesson }) else null)
        }
    }
    if (adding || edit != null) {
        LessonEditor(model, own, edit) { adding = false; edit = null }
    }
}

@Composable
private fun LessonEditor(model: DiaryModel, assignments: List<JSONObject>, original: JSONObject?, close: () -> Unit) {
    var assignmentId by remember { mutableStateOf(original?.text("assignment_id") ?: assignments.first().id()) }
    var start by remember { mutableStateOf(original?.let { editableTime(it.text("starts_at")) } ?: "") }
    var end by remember { mutableStateOf(original?.let { editableTime(it.text("ends_at")) } ?: "") }
    var room by remember { mutableStateOf(original?.text("room").orEmpty()) }
    val startDate = runCatching { LocalDateTime.parse(start, timeFormat).atZone(COLLEGE_ZONE) }.getOrNull()
    val endDate = runCatching { LocalDateTime.parse(end, timeFormat).atZone(COLLEGE_ZONE) }.getOrNull()
    val valid = startDate != null && endDate != null && endDate.isAfter(startDate)
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(if (original == null) R.string.add else R.string.edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val choices = assignments.map { it.id() to "${model.group(it.text("group_id"))} · ${model.subject(it)}" }
                Picker(stringResource(R.string.subjects), assignmentId, choices, { assignmentId = it })
                DiaryField(start, { start = it }, label = { Text(stringResource(R.string.starts)) }, singleLine = true)
                DiaryField(end, { end = it }, label = { Text(stringResource(R.string.ends)) }, singleLine = true)
                DiaryField(room, { room = it }, label = { Text(stringResource(R.string.room)) }, singleLine = true)
                if (!valid && start.isNotBlank() && end.isNotBlank()) Text(stringResource(R.string.invalid_time),
                    color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = {
            TextButton(enabled = valid && !model.busy, onClick = {
                val assignment = assignments.first { it.id() == assignmentId }
                model.modify("lessons", if (original == null) "POST" else "PATCH",
                    obj("assignment_id" to assignmentId, "group_id" to assignment.text("group_id"),
                        "starts_at" to startDate?.toInstant().toString(), "ends_at" to endDate?.toInstant().toString(),
                        "room" to room.trim()), original?.id(), close)
            }) { Text(stringResource(R.string.save)) }
        }, dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } })
}

@Composable
fun GroupsScreen(model: DiaryModel, open: (String) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<JSONObject?>(null) }
    val groups = model.rows("groups")
    Feed {
        item { HeaderAction(stringResource(R.string.groups), model.online) { adding = true } }
        if (groups.isEmpty()) item { Empty() }
        items(groups, key = { it.id() }) { group ->
            CardRow(group.groupTitle(), click = { open(group.id()) }) {
                if (model.online && group.text("owner_id") == model.userId) {
                    IconButton(onClick = { removing = group }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                }
            }
        }
    }
    if (adding) EditName(R.string.group_code, "", model.busy, { adding = false }) { value ->
        model.modify("groups", "POST", obj("code" to value, "owner_id" to model.userId)) { adding = false }
    }
    removing?.let { record ->
        ConfirmDelete({ removing = null }, model.busy) { model.modify("groups", "DELETE", id = record.id()) { removing = null } }
    }
}

@Composable
fun StudentsScreen(model: DiaryModel, groupId: String, open: (String) -> Unit) {
    var edit by remember { mutableStateOf<JSONObject?>(null) }
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<JSONObject?>(null) }
    val students = model.rows("students").filter { it.text("group_id") == groupId }
    val writable = model.online && model.row("groups", groupId)?.text("owner_id") == model.userId
    Feed {
        item { HeaderAction(model.group(groupId), writable) { adding = true } }
        if (students.isEmpty()) item { Empty() }
        items(students, key = { it.id() }) { student ->
            CardRow(student.text("name"), student.text("student_number"), { open(student.id()) }) {
                if (writable) {
                    IconButton(onClick = { edit = student }) { Icon(Icons.Default.Edit, stringResource(R.string.edit)) }
                    IconButton(onClick = { removing = student }) { Icon(Icons.Default.Delete, stringResource(R.string.delete)) }
                }
            }
        }
    }
    if (adding || edit != null) {
        val selected = edit
        EditName(R.string.name, selected?.text("name").orEmpty(), model.busy, { adding = false; edit = null }) { value ->
            val data = if (selected == null) obj("name" to value, "group_id" to groupId) else obj("name" to value)
            model.modify("students", if (selected == null) "POST" else "PATCH", data, selected?.id()) {
                adding = false
                edit = null
            }
        }
    }
    removing?.let { record ->
        ConfirmDelete({ removing = null }, model.busy) { model.modify("students", "DELETE", id = record.id()) { removing = null } }
    }
}

@Composable
private fun HeaderAction(title: String, enabled: Boolean, action: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        SectionTitle(title)
        if (enabled) FilledIconButton(onClick = action) { Icon(Icons.Default.Add, stringResource(R.string.add)) }
    }
}

@Composable
private fun EditName(label: Int, initial: String, busy: Boolean, close: () -> Unit, save: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(label)) },
        text = { DiaryField(value, { value = it.take(120) }, singleLine = true) },
        confirmButton = { TextButton(onClick = { save(value.trim()) }, enabled = value.isNotBlank() && !busy) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun ConfirmDelete(close: () -> Unit, busy: Boolean, delete: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.delete)) },
        text = { Text(stringResource(R.string.delete_warning)) },
        confirmButton = { TextButton(onClick = delete, enabled = !busy) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } })
}

@Composable
private fun Picker(label: String, value: String, options: List<Pair<String, String>>, change: (String) -> Unit,
                   modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    Box(modifier) {
        FilledTonalButton(onClick = { visible = true }) {
            val current = options.find { it.first == value }?.second
            Text(if (current.isNullOrBlank()) label else "$label · $current")
        }
        DropdownMenu(expanded = visible, onDismissRequest = { visible = false }) {
            options.forEach { (key, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { change(key); visible = false })
            }
        }
    }
}

@Composable
fun LessonRegister(model: DiaryModel, lessonId: String) {
    val lesson = model.row("lessons", lessonId) ?: run { Empty(); return }
    val assignment = model.assignment(lesson)
    val group = lesson.text("group_id")
    val marks = model.rows("marks").filter { it.text("lesson_id") == lessonId }.associateBy { it.text("student_id") }
    val students = model.rows("students").filter { it.text("group_id") == group }
    val editable = model.teacher && model.online && assignment?.text("teacher_id") == model.userId
    var selected by remember { mutableStateOf<JSONObject?>(null) }
    Feed {
        item { LessonCard(model, lesson, {}) }
        if (students.isEmpty()) item { Empty() }
        items(students, key = { it.id() }) { student ->
            val mark = marks[student.id()]
            CardRow(student.text("name"), markLabel(mark), if (editable) ({ selected = student }) else null) {
                if (editable) IconButton(onClick = { selected = student }) {
                    Icon(Icons.Default.Edit, stringResource(R.string.edit))
                }
            }
        }
    }
    selected?.let { student ->
        MarkEditor(student.text("name"), marks[student.id()], model.busy, { selected = null }) { grade, attendance ->
            model.modify("marks", "POST", obj("lesson_id" to lessonId, "group_id" to group,
                "student_id" to student.id(), "grade" to grade, "attendance" to attendance)) { selected = null }
        }
    }
}

@Composable
private fun markLabel(mark: JSONObject?): String {
    val grade = mark?.text("grade")?.ifBlank { "—" } ?: "—"
    val attendance = when (mark?.text("attendance")) {
        "present" -> R.string.present
        "absent" -> R.string.absent
        else -> R.string.unmarked
    }
    return "${stringResource(R.string.grade)} $grade · ${stringResource(attendance)}"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MarkEditor(name: String, original: JSONObject?, busy: Boolean, close: () -> Unit,
                       save: (Int?, String?) -> Unit) {
    var grade by remember { mutableStateOf(original?.text("grade").orEmpty()) }
    var attendance by remember { mutableStateOf(original?.text("attendance").orEmpty()) }
    AlertDialog(onDismissRequest = close, title = { Text(name) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.grade), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("2", "3", "4", "5", "").forEach { score ->
                    FilterChip(
                        selected = grade == score,
                        onClick = { grade = score },
                        label = { Text(score.ifBlank { "—" }) }
                    )
                }
            }
            Text(stringResource(R.string.attendance), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("present" to R.string.present, "absent" to R.string.absent, "" to R.string.unmarked)
                    .forEach { (value, label) ->
                        FilterChip(
                            selected = attendance == value,
                            onClick = { attendance = value },
                            label = { Text(stringResource(label)) }
                        )
                    }
            }
        }
    }, confirmButton = { TextButton(onClick = { save(grade.toIntOrNull(), attendance.ifBlank { null }) },
        enabled = !busy) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } })
}

@Composable
fun MarksOverview(model: DiaryModel, student: String) {
    val marks = model.rows("marks").filter { it.text("student_id") == student }
    val lessons = model.rows("lessons").associateBy { it.id() }
    Feed {
        item {
            val name = model.row("students", student)?.text("name").orEmpty()
            SectionTitle(name.ifBlank { stringResource(R.string.journal) })
        }
        item { Summary(marks) }
        if (marks.isEmpty()) item { Empty() }
        items(marks.sortedByDescending { lessons[it.text("lesson_id")]?.text("starts_at") }) { mark ->
            val lesson = lessons[mark.text("lesson_id")]
            val title = model.subject(lesson?.let(model::assignment)).ifBlank { stringResource(R.string.grade) }
            CardRow(title, listOfNotNull(lesson?.let { displayTime(it.text("starts_at")) }, markLabel(mark)).joinToString(" · "))
        }
    }
}

@Composable
private fun Summary(marks: List<JSONObject>) {
    val grades = marks.mapNotNull { it.text("grade").toIntOrNull() }
    val present = marks.count { it.text("attendance") == "present" }
    val absent = marks.count { it.text("attendance") == "absent" }
    val locale = LocalConfiguration.current.locales[0]
    val average = if (grades.isEmpty()) "—" else NumberFormat.getNumberInstance(locale).apply {
        maximumFractionDigits = 2
    }.format(grades.average())
    val percentage = if (present + absent == 0) "—" else NumberFormat.getPercentInstance(locale).format(present.toDouble() / (present + absent))
    CardRow("${stringResource(R.string.average)} $average",
        "${stringResource(R.string.attendance)} $percentage · ${stringResource(R.string.marks_summary, present, absent)}")
}

@Composable
fun ReportsScreen(model: DiaryModel) {
    var group by rememberSaveable { mutableStateOf("") }
    var subject by rememberSaveable { mutableStateOf("") }
    var start by rememberSaveable { mutableStateOf("") }
    var end by rememberSaveable { mutableStateOf("") }
    val dateStart = runCatching { LocalDate.parse(start) }.getOrNull()
    val dateEnd = runCatching { LocalDate.parse(end) }.getOrNull()
    val valid = (start.isBlank() || dateStart != null) && (end.isBlank() || dateEnd != null) &&
        (dateStart == null || dateEnd == null || !dateEnd.isBefore(dateStart))
    val lessons = model.rows("lessons").filter { lesson ->
        val date = runCatching { Instant.parse(lesson.text("starts_at")).atZone(COLLEGE_ZONE).toLocalDate() }.getOrNull()
        valid && (group.isEmpty() || lesson.text("group_id") == group) &&
            (subject.isEmpty() || model.assignment(lesson)?.text("subject_id") == subject) &&
            date != null && (dateStart == null || !date.isBefore(dateStart)) && (dateEnd == null || !date.isAfter(dateEnd))
    }.map { it.id() }.toSet()
    val marks = model.rows("marks").filter { it.text("lesson_id") in lessons }
    val all = stringResource(R.string.all)
    val locale = LocalConfiguration.current.locales[0].language
    val subjects = model.rows("subjects").map { it.id() to it.text("name_$locale").ifBlank { it.text("name_en") } }
    Feed {
        item {
            Picker(stringResource(R.string.group), group,
                listOf("" to all) + model.rows("groups").map { it.id() to it.groupTitle() }, { group = it })
            Picker(stringResource(R.string.subjects), subject, listOf("" to all) + subjects, { subject = it })
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                DiaryField(start, { start = it.take(10) }, label = { Text(stringResource(R.string.from_date)) },
                    singleLine = true, modifier = Modifier.weight(1f), isError = !valid)
                DiaryField(end, { end = it.take(10) }, label = { Text(stringResource(R.string.to_date)) },
                    singleLine = true, modifier = Modifier.weight(1f), isError = !valid)
            }
        }
        item { Summary(marks) }
        val byStudent = marks.groupBy { it.text("student_id") }
        items(model.rows("students").filter { it.id() in byStudent }, key = { it.id() }) { student ->
            Text(student.text("name"), fontWeight = FontWeight.SemiBold)
            Summary(byStudent[student.id()].orEmpty())
        }
    }
}

@Composable
fun ContactsScreen(model: DiaryModel, open: (String, String) -> Unit) {
    LaunchedEffect(model.online) { if (model.online) model.loadContacts() }
    Feed {
        item {
            Text(stringResource(R.string.chat_notice), color = MaterialTheme.colorScheme.onSurfaceVariant)
            SectionTitle(stringResource(R.string.contacts))
        }
        if (model.contacts.isEmpty()) item { Empty() }
        items(model.contacts, key = { it.id() }) { contact ->
            CardRow(contact.text("name"), click = if (model.online) ({
                model.openChat(contact.id()) { open(it, contact.id()) }
            }) else null)
        }
    }
}

@Composable
fun ConversationScreen(model: DiaryModel, conversation: String, contact: String) {
    var text by rememberSaveable(conversation) { mutableStateOf("") }
    var pendingId by rememberSaveable(conversation) { mutableStateOf(UUID.randomUUID().toString()) }
    var sending by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    DisposableEffect(conversation, model.online) {
        val jobs = if (model.online) model.watchChat(conversation) else emptyList()
        onDispose { jobs.forEach { it.cancel() } }
    }
    LaunchedEffect(model.messages.size) {
        if (model.messages.isNotEmpty()) list.scrollToItem(model.messages.lastIndex)
    }
    Column(Modifier.fillMaxSize().imePadding().padding(start = 12.dp, end = 12.dp, bottom = 12.dp,
        top = LocalDiaryTopInset.current + 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val participant = model.contacts.firstOrNull { it.id() == contact }?.text("name").orEmpty()
        if (participant.isNotBlank()) SectionTitle(participant)
        Text(stringResource(R.string.chat_notice), style = MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.weight(1f), state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(model.messages, key = { it.id() }) { message ->
                val mine = message.text("sender_id") == model.userId
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                    Surface(color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                        shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth(.8f)) {
                        Column(Modifier.padding(12.dp)) {
                            Text(message.text("body"))
                            Text(displayTime(message.text("sent_at")), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            DiaryField(text, { text = it.take(4000); pendingId = UUID.randomUUID().toString() },
                modifier = Modifier.weight(1f), label = { Text(stringResource(R.string.message)) }, maxLines = 4,
                enabled = !sending && model.online)
            IconButton(enabled = model.online && !sending && text.isNotBlank(), onClick = {
                sending = true
                model.sendMessage(conversation, pendingId, text) {
                    text = ""
                    pendingId = UUID.randomUUID().toString()
                }.invokeOnCompletion { sending = false }
            }) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.send)) }
        }
    }
}
