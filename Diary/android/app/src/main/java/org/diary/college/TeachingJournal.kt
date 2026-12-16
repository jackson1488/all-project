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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

internal fun lessonDay(lesson: JSONObject): LocalDate? =
    runCatching { Instant.parse(lesson.text("starts_at")).atZone(COLLEGE_ZONE).toLocalDate() }.getOrNull()

private val StudentWidth = 112.dp
private val LessonWidth = 60.dp

@Composable
fun TeachingJournal(model: DiaryModel, groupId: String, openStudent: (String) -> Unit) {
    val assignments = model.rows("assignments").filter {
        it.text("group_id") == groupId && it.text("teacher_id") == model.userId && it.optBoolean("active", true)
    }
    var monthKey by rememberSaveable(groupId) { mutableStateOf(YearMonth.now(COLLEGE_ZONE).toString()) }
    var assignmentId by rememberSaveable(groupId) { mutableStateOf("") }
    val month = YearMonth.parse(monthKey)
    val locale = LocalConfiguration.current.locales[0]
    val active = assignments.find { it.id() == assignmentId } ?: assignments.firstOrNull()
    val students = model.rows("students").filter { it.text("group_id") == groupId }
    val lessons = model.rows("lessons").filter {
        active != null && it.text("assignment_id") == active.id() && lessonDay(it)?.let(YearMonth::from) == month
    }.sortedBy { it.text("starts_at") }
    val marks = model.rows("marks").filter { it.text("group_id") == groupId }
        .associateBy { it.text("lesson_id") to it.text("student_id") }
    val horizontal = rememberScrollState()
    val dayFormat = DateTimeFormatter.ofPattern("dd.MM", locale)
    val monthTitle = month.format(DateTimeFormatter.ofPattern("LLLL yyyy", locale))
    val subjectTitle = if (active == null) "" else model.subject(active)
    val absentLabel = stringResource(R.string.absent)
    val averageHeader = stringResource(R.string.average)
    val finalHeader = stringResource(R.string.final_grade)
    val exportHeaders = listOf(stringResource(R.string.student)) +
        lessons.mapIndexed { index, lesson -> "${index + 1} · ${lessonDay(lesson)?.format(dayFormat).orEmpty()}" } +
        listOf(averageHeader, finalHeader)
    val exportRows = students.map { student ->
        val grades = lessons.mapNotNull { lesson ->
            marks[lesson.id() to student.id()]?.takeUnless { it.text("attendance") == "absent" }
                ?.text("grade")?.toIntOrNull()
        }
        val average = if (grades.isEmpty()) "" else formatAverage(grades, locale)
        val result = grades.takeIf { it.isNotEmpty() }?.average()
            ?.let { kotlin.math.round(it).toInt().toString() }.orEmpty()
        listOf(student.text("name")) + lessons.map { lesson ->
            val mark = marks[lesson.id() to student.id()]
            if (mark?.text("attendance") == "absent") absentLabel else mark?.text("grade").orEmpty()
        } + listOf(average, result)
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
                    lessons.forEachIndexed { index, lesson ->
                        Box(Modifier.width(LessonWidth).padding(6.dp), contentAlignment = Alignment.Center) {
                            Text("${index + 1}\n${lessonDay(lesson)?.format(dayFormat).orEmpty()}",
                                style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
                        }
                    }
                    HeaderJournalCell(averageHeader)
                    HeaderJournalCell(finalHeader)
                }
            }
            items(students, key = { it.id() }) { student ->
                val grades = lessons.mapNotNull { lesson ->
                    marks[lesson.id() to student.id()]?.takeUnless { it.text("attendance") == "absent" }
                        ?.text("grade")?.toIntOrNull()
                }
                JournalRow(student.text("name"), horizontal, onName = { openStudent(student.id()) }) {
                    lessons.forEach { lesson ->
                        val mark = marks[lesson.id() to student.id()]
                        val absent = mark?.text("attendance") == "absent"
                        val grade = mark?.text("grade").orEmpty()
                        val value = if (absent) stringResource(R.string.absent) else grade
                        JournalGradeCell(
                            model = model,
                            groupId = groupId,
                            student = student,
                            lesson = lesson,
                            mark = mark,
                            value = value,
                            enabled = model.online && !model.busy,
                            isAbsent = absent,
                            graded = grade.isNotEmpty()
                        )
                    }
                    JournalDataCell(if (grades.isEmpty()) "" else formatAverage(grades, locale))
                    JournalDataCell(grades.takeIf { it.isNotEmpty() }?.average()
                        ?.let { kotlin.math.round(it).toInt().toString() }.orEmpty())
                }
            }
        }
    }
}

private fun formatAverage(grades: List<Int>, locale: java.util.Locale): String =
    java.text.NumberFormat.getNumberInstance(locale).apply {
        maximumFractionDigits = 2
    }.format(grades.average())

@Composable
private fun HeaderJournalCell(value: String) {
    Box(Modifier.width(58.dp).padding(4.dp), contentAlignment = Alignment.Center) {
        Text(value, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
    }
}

@Composable
private fun JournalDataCell(value: String) {
    Surface(
        Modifier.width(58.dp).heightIn(min = 43.dp).padding(3.dp),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(value, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun JournalGradeCell(
    model: DiaryModel,
    groupId: String,
    student: JSONObject,
    lesson: JSONObject,
    mark: JSONObject?,
    value: String,
    enabled: Boolean,
    isAbsent: Boolean,
    graded: Boolean
) {
    val absentLabel = stringResource(R.string.absent)
    var expanded by remember { mutableStateOf(false) }
    Box {
        Surface(
            Modifier.width(LessonWidth).heightIn(min = 43.dp).padding(3.dp).clickable(enabled = enabled) {
                expanded = true
            },
            shape = MaterialTheme.shapes.small,
            color = when {
                isAbsent -> MaterialTheme.colorScheme.errorContainer
                graded -> MaterialTheme.colorScheme.primaryContainer
                else -> MaterialTheme.colorScheme.surface
            }
        ) {
            Box(contentAlignment = Alignment.Center) { Text(value) }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.clear_mark)) }, onClick = {
                saveJournalMark(model, groupId, student, lesson, mark, "")
                expanded = false
            })
            DropdownMenuItem(text = { Text(absentLabel) }, onClick = {
                saveJournalMark(model, groupId, student, lesson, mark, "absent")
                expanded = false
            })
            listOf("2", "3", "4", "5").forEach { grade ->
                DropdownMenuItem(text = { Text(grade) }, onClick = {
                    saveJournalMark(model, groupId, student, lesson, mark, grade)
                    expanded = false
                })
            }
        }
    }
}

private fun saveJournalMark(
    model: DiaryModel,
    groupId: String,
    student: JSONObject,
    lesson: JSONObject,
    original: JSONObject?,
    selected: String
) {
    val current = if (original?.text("attendance") == "absent") "absent" else original?.text("grade").orEmpty()
    val value = if (current == selected) "" else selected
    model.modify("marks", "POST", obj(
        "lesson_id" to lesson.id(),
        "group_id" to groupId,
        "student_id" to student.id(),
        "grade" to value.toIntOrNull(),
        "attendance" to when {
            value == "absent" -> "absent"
            value.isNotEmpty() -> "present"
            else -> null
        }
    ))
}

@Composable
private fun JournalRow(name: String, horizontal: ScrollState, onName: (() -> Unit)? = null,
                       cells: @Composable RowScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.small) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.width(StudentWidth).then(
                if (onName != null) Modifier.clickable(onClick = onName) else Modifier
            ).padding(horizontal = 8.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(Modifier.weight(1f).horizontalScroll(horizontal), verticalAlignment = Alignment.CenterVertically,
                content = cells)
        }
    }
}
