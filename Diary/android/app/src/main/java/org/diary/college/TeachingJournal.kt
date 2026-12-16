package org.diary.college

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

internal fun lessonDay(lesson: JSONObject): LocalDate? =
    runCatching { Instant.parse(lesson.text("starts_at")).atZone(COLLEGE_ZONE).toLocalDate() }.getOrNull()

private data class SelectedCell(val student: JSONObject, val lesson: JSONObject)
private val StudentWidth = 132.dp
private val LessonWidth = 59.dp

@Composable
fun TeachingJournal(model: DiaryModel, groupId: String, openStudent: (String) -> Unit) {
    val assignments = model.rows("assignments").filter {
        it.text("group_id") == groupId && it.text("teacher_id") == model.userId && it.optBoolean("active", true)
    }
    var monthKey by rememberSaveable(groupId) { mutableStateOf(YearMonth.now(COLLEGE_ZONE).toString()) }
    var assignmentId by rememberSaveable(groupId) { mutableStateOf("") }
    var selected by remember { mutableStateOf<SelectedCell?>(null) }
    val month = YearMonth.parse(monthKey)
    val locale = LocalConfiguration.current.locales[0]
    val active = assignments.find { it.id() == assignmentId } ?: assignments.firstOrNull()
    val students = model.rows("students").filter { it.text("group_id") == groupId }
    val lessons = model.rows("lessons").filter {
        active != null && it.text("assignment_id") == active.id() && lessonDay(it)?.let(YearMonth::from) == month
    }
    val marks = model.rows("marks").filter { it.text("group_id") == groupId }
        .associateBy { it.text("lesson_id") to it.text("student_id") }
    val horizontal = rememberScrollState()
    val dayFormat = DateTimeFormatter.ofPattern("dd.MM", locale)
    val monthTitle = month.format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))
    val subjectTitle = if (active == null) "" else model.subject(active)
    val absentLabel = stringResource(R.string.absent)
    val exportHeaders = listOf(stringResource(R.string.student)) +
        lessons.map { lessonDay(it)?.format(dayFormat).orEmpty() }
    val exportRows = students.map { student ->
        listOf(student.text("name")) + lessons.map { lesson ->
            val mark = marks[lesson.id() to student.id()]
            if (mark?.text("attendance") == "absent") absentLabel
            else mark?.text("grade")?.ifBlank { "—" } ?: "—"
        }
    }

    Feed {
        item {
            SectionTitle(model.group(groupId))
            if (assignments.size > 1) {
                Picker(stringResource(R.string.subjects), active?.id().orEmpty(),
                    assignments.map { it.id() to model.subject(it) }, { assignmentId = it })
            } else if (active != null) {
                Text(model.subject(active), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { monthKey = month.minusMonths(1).toString() }) {
                    Icon(Icons.Default.ChevronLeft, stringResource(R.string.previous_month))
                }
                Text(monthTitle,
                    Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = { monthKey = month.plusMonths(1).toString() }) {
                    Icon(Icons.Default.ChevronRight, stringResource(R.string.next_month))
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                JournalPdfExportButton(
                    model = model,
                    fileName = "${model.group(groupId)}_${subjectTitle}_$monthKey",
                    title = stringResource(R.string.journal),
                    subtitle = listOf(model.group(groupId), subjectTitle, monthTitle)
                        .filter(String::isNotBlank).joinToString(" · "),
                    headers = exportHeaders,
                    rows = exportRows,
                    enabled = lessons.isNotEmpty() && students.isNotEmpty()
                )
            }
        }
        if (lessons.isEmpty() || students.isEmpty()) {
            item { Empty() }
        } else {
            item {
                JournalRow(stringResource(R.string.student), horizontal) {
                    lessons.forEach { lesson ->
                        Box(Modifier.width(LessonWidth).padding(6.dp), contentAlignment = Alignment.Center) {
                            Text(lessonDay(lesson)?.format(dayFormat).orEmpty(), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            items(students, key = { it.id() }) { student ->
                JournalRow(student.text("name"), horizontal, onName = { openStudent(student.id()) }) {
                    lessons.forEach { lesson ->
                        val mark = marks[lesson.id() to student.id()]
                        val absent = mark?.text("attendance") == "absent"
                        val grade = mark?.text("grade").orEmpty()
                        val value = if (absent) stringResource(R.string.absent) else grade.ifBlank { "—" }
                        val enabled = model.online && !model.busy
                        Surface(
                            Modifier.width(LessonWidth).heightIn(min = 43.dp).padding(3.dp).clickable(enabled = enabled) {
                                selected = SelectedCell(student, lesson)
                            },
                            shape = MaterialTheme.shapes.small,
                            color = when {
                                absent -> MaterialTheme.colorScheme.errorContainer
                                grade.isNotEmpty() -> MaterialTheme.colorScheme.primaryContainer
                                else -> MaterialTheme.colorScheme.surface
                            }
                        ) {
                            Box(contentAlignment = Alignment.Center) { Text(value) }
                        }
                    }
                }
            }
        }
    }
    selected?.let { (student, lesson) ->
        MarkEditor(student.text("name"), marks[lesson.id() to student.id()], model.busy, { selected = null }) { grade, attendance ->
            model.modify("marks", "POST", obj("lesson_id" to lesson.id(), "group_id" to groupId,
                "student_id" to student.id(), "grade" to grade, "attendance" to attendance)) { selected = null }
        }
    }
}

@Composable
private fun JournalRow(name: String, horizontal: ScrollState, onName: (() -> Unit)? = null,
                       cells: @Composable RowScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.small) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.width(StudentWidth).then(
                if (onName != null) Modifier.clickable(onClick = onName) else Modifier
            ).padding(horizontal = 10.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge)
            Row(Modifier.weight(1f).horizontalScroll(horizontal), verticalAlignment = Alignment.CenterVertically,
                content = cells)
        }
    }
}
