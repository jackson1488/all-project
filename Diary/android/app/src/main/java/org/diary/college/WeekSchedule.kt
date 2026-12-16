package org.diary.college

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.TemporalAdjusters

@Composable
fun ScheduleScreen(model: DiaryModel, open: (String) -> Unit) {
    var selectedDay by rememberSaveable { mutableStateOf(LocalDate.now(COLLEGE_ZONE).toString()) }
    var selectedGroup by rememberSaveable { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<JSONObject?>(null) }
    val day = LocalDate.parse(selectedDay)
    val monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val locale = LocalConfiguration.current.locales[0]
    val dayFormat = DateTimeFormatter.ofPattern("EEE", locale)
    val dateFormat = DateTimeFormatter.ofPattern("dd.MM", locale)
    val own = model.rows("assignments").filter { it.text("teacher_id") == model.userId && it.optBoolean("active", true) }
    val lessons = model.timetable().filter {
        lessonDay(it) == day && (selectedGroup.isEmpty() || it.text("group_id") == selectedGroup)
    }
    Feed {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { selectedDay = day.minusWeeks(1).toString() }) {
                    Icon(Icons.Default.ChevronLeft, stringResource(R.string.previous_week))
                }
                Text(day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)),
                    Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = { selectedDay = day.plusWeeks(1).toString() }) {
                    Icon(Icons.Default.ChevronRight, stringResource(R.string.next_week))
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items((0L..6L).map(monday::plusDays), key = { it.toString() }) { date ->
                    FilterChip(selected = day == date, onClick = { selectedDay = date.toString() },
                        label = {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(vertical = 3.dp)) {
                                Text(date.format(dayFormat), style = MaterialTheme.typography.labelSmall)
                                Text(date.format(dateFormat))
                            }
                        })
                }
            }
        }
        if (model.teacher) item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Picker(stringResource(R.string.group), selectedGroup,
                    listOf("" to stringResource(R.string.all)) + model.rows("groups").map { it.id() to it.groupTitle() },
                    { selectedGroup = it }, Modifier.weight(1f))
                if (own.isNotEmpty() && model.online) IconButton(onClick = { adding = true }) {
                    Icon(Icons.Default.Add, stringResource(R.string.add))
                }
            }
        }
        if (lessons.isEmpty()) item { Empty() }
        items(lessons, key = { it.id() }) { lesson ->
            ScheduleLesson(model, lesson, if (model.teacher) ({ open(lesson.id()) }) else null,
                if (model.teacher && model.online) ({ editing = lesson }) else null)
        }
    }
    if ((adding || editing != null) && own.isNotEmpty()) {
        LessonEditor(model, own, editing) { adding = false; editing = null }
    }
}

@Composable
internal fun ScheduleLesson(model: DiaryModel, lesson: JSONObject, open: (() -> Unit)? = null,
                            edit: (() -> Unit)? = null) {
    val locale = LocalConfiguration.current.locales[0]
    val clock = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
    fun time(key: String) = runCatching { Instant.parse(lesson.text(key)).atZone(COLLEGE_ZONE).format(clock) }.getOrDefault("")
    val previous = model.rows("lessons").lastOrNull {
        it.text("assignment_id") == lesson.text("assignment_id") && it.text("starts_at") < lesson.text("starts_at")
    }?.text("homework").orEmpty()
    val assignment = model.assignment(lesson)
    val colors = MaterialTheme.colorScheme
    val content: @Composable ColumnScope.() -> Unit = {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${time("starts_at")} – ${time("ends_at")}", color = colors.primary, style = MaterialTheme.typography.labelLarge)
                    Text(model.subject(assignment), style = MaterialTheme.typography.titleMedium)
                }
                if (edit != null) IconButton(onClick = edit) { Icon(Icons.Default.Edit, stringResource(R.string.edit)) }
            }
            ScheduleLine(stringResource(if (model.teacher) R.string.group else R.string.teacher),
                if (model.teacher) model.group(lesson.text("group_id")) else assignment?.optJSONObject("profiles")?.text("name").orEmpty())
            ScheduleLine(stringResource(R.string.room), lesson.text("room"))
            ScheduleLine(stringResource(R.string.lesson_topic), lesson.text("topic"))
            ScheduleLine(stringResource(R.string.homework), lesson.text("homework"))
            if (previous.isNotBlank()) ScheduleLine(stringResource(R.string.previous_homework), previous)
        }
    }
    val cardColors = CardDefaults.cardColors(containerColor = colors.surfaceContainer)
    if (open == null) Card(colors = cardColors, modifier = Modifier.fillMaxWidth(), content = content)
    else Card(onClick = open, colors = cardColors, modifier = Modifier.fillMaxWidth(), content = content)
}

@Composable
private fun ScheduleLine(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, Modifier.widthIn(min = 88.dp), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value.ifBlank { "—" }, style = MaterialTheme.typography.bodyMedium)
    }
}
