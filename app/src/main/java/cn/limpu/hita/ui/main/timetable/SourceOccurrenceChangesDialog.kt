package cn.limpu.hita.ui.main.timetable

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cn.limpu.hita.R
import cn.limpu.hita.data.repository.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val PendingChangeRow.previouslyKept: Boolean
    get() = sourceBeforeLesson != null || sourceAfterLesson != null

@Composable
internal fun SourceOccurrenceChangesDialog(
    updates: List<PendingCourseUpdate>, onDismiss: () -> Unit,
    onConfirm: (Set<String>, Set<String>) -> Unit,
    choices: MutableMap<Pair<String, Boolean>, Boolean> = remember { mutableStateMapOf() },
    batchContent: (@Composable () -> Unit)? = null,
) {
    val rows = updates.flatMap { it.rows }.filter { it.isOccurrenceChange() }
    val conflicts = updates.filter { it.localChanged }.flatMap { it.rows }.mapTo(hashSetOf()) { it.fingerprint }
    val single = rows.singleOrNull()
    fun key(row: PendingChangeRow) = row.fingerprint to (row.fingerprint in conflicts || row.previouslyKept)
    // null 表示稍后决定。处理另一门课时，不能把这些课次算作已保留或已接受。
    fun selection(row: PendingChangeRow): Boolean? = choices[key(row)] ?: true.takeUnless { key(row).second }
    fun submit(adopted: Set<String>, kept: Set<String>) {
        onConfirm(adopted, kept)
        onDismiss()
    }
    // 应用内深浅色与系统资源可能不同，按弹窗实际底色保证文字清晰。
    val palette = MaterialTheme.colorScheme
    val surface = palette.surfaceContainerHigh
    val ink = when {
        surface.luminance() < 0.18f && palette.onSurface.luminance() < 0.45f -> Color.White
        surface.luminance() > 0.6f && palette.onSurface.luminance() > 0.3f -> Color.Black
        else -> palette.onSurface
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.padding(16.dp).widthIn(max = 500.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = surface, contentColor = ink,
        ) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.timetable_change_dialog_title), Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.timetable_history_close), color = lerp(palette.primary, ink, .25f))
                    }
                }
                LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (batchContent != null) item { batchContent() }
                    items(rows, key = { it.fingerprint }) { row ->
                        Column {
                            LessonComparison(row, row.fingerprint in conflicts)
                            if (single == null) {
                                val selected = selection(row)
                                Row(Modifier.fillMaxWidth().selectableGroup()) {
                                    listOf(false, true).forEach { adopt ->
                                        Row(Modifier.weight(1f).heightIn(min = 48.dp).selectable(
                                            selected = selected == adopt, role = Role.RadioButton,
                                            onClick = { choices[key(row)] = adopt },
                                        ), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                            verticalAlignment = Alignment.CenterVertically) {
                                            RadioButton(selected = selected == adopt, onClick = null)
                                            Text(actionText(row, adopt), style = MaterialTheme.typography.labelLarge)
                                        }
                                    }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (single != null) {
                    val id = setOf(single.fingerprint)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(onClick = { submit(emptySet(), id) }, modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(8.dp)) { Text(actionText(single, false), color = ink) }
                        Button(onClick = { submit(id, emptySet()) }, modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(8.dp)) { Text(actionText(single, true)) }
                    }
                } else {
                    val adopted = rows.filter { selection(it) == true }.mapTo(linkedSetOf()) { it.fingerprint }
                    val kept = rows.filter { selection(it) == false }.mapTo(linkedSetOf()) { it.fingerprint }
                    if (rows.size > adopted.size + kept.size) {
                        Text(stringResource(R.string.timetable_source_later), style = MaterialTheme.typography.bodySmall,
                            color = ink.copy(alpha = .78f))
                    }
                    Button(onClick = { submit(adopted, kept) }, enabled = adopted.isNotEmpty() || kept.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.timetable_source_apply)) }
                }
            }
        }
    }
}

@Composable
private fun actionText(row: PendingChangeRow, adopt: Boolean) = stringResource(when {
    row.kind == PendingChangeKind.LESSON_ADDED -> if (adopt) R.string.timetable_source_add else R.string.timetable_source_skip
    !adopt -> R.string.timetable_source_keep
    row.kind == PendingChangeKind.LESSON_REMOVED -> R.string.timetable_source_remove
    else -> R.string.timetable_source_accept
})

private val timeFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)
private fun Long.localTime() = Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault())

@Composable
private fun LessonComparison(row: PendingChangeRow, conflict: Boolean) {
    val old = row.beforeLesson
    val new = row.afterLesson
    val title = when (row.kind) {
        PendingChangeKind.LESSON_MOVED -> if (old?.place != new?.place || old?.teacher != new?.teacher)
            R.string.timetable_source_multiple else R.string.timetable_change_time_adjusted
        PendingChangeKind.LESSON_REMOVED -> R.string.timetable_source_cancelled
        PendingChangeKind.LESSON_ADDED -> R.string.timetable_change_slot_added
        else -> when {
            old?.place == new?.place && old?.teacher != new?.teacher -> R.string.timetable_change_teacher_adjusted
            old?.place != new?.place && old?.teacher == new?.teacher -> R.string.timetable_change_place_adjusted
            else -> R.string.timetable_diff_details
        }
    }
    Text(stringResource(R.string.timetable_source_heading, row.name, stringResource(title)),
        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    if (conflict || row.previouslyKept) {
        val hint = when {
            row.sourceAfterLesson != null -> R.string.timetable_source_restored
            conflict -> R.string.timetable_source_review
            else -> R.string.timetable_source_previous
        }
        Text(stringResource(hint), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall,
            color = if (conflict) lerp(MaterialTheme.colorScheme.error, LocalContentColor.current, .25f)
                else LocalContentColor.current.copy(alpha = .78f))
    }
    val weekdays = stringArrayResource(R.array.dow2)
    val from = old?.fromMillis?.localTime()
    val to = new?.fromMillis?.localTime()
    val pattern = if (from != null && to != null && from.year != to.year) "yyyy 年 M 月 d 日" else "M 月 d 日"
    val date = remember(pattern) { DateTimeFormatter.ofPattern(pattern, Locale.CHINA) }
    fun hours(lesson: MergeLesson) = timeFormat.format(lesson.fromMillis.localTime()) + "–" +
        timeFormat.format(lesson.toMillis.localTime())
    Spacer(Modifier.height(6.dp))
    ComparisonLine("", stringResource(R.string.timetable_source_before), stringResource(R.string.timetable_source_after), heading = true)
    ComparisonLine(stringResource(R.string.dialog_date), from?.format(date), to?.format(date))
    ComparisonLine(stringResource(R.string.name_week), from?.let { weekdays[it.dayOfWeek.value - 1] }, to?.let { weekdays[it.dayOfWeek.value - 1] })
    ComparisonLine(stringResource(R.string.dialog_time), old?.let(::hours), new?.let(::hours))
    ComparisonLine(stringResource(R.string.dialog_classroom), old?.place, new?.place)
    ComparisonLine(stringResource(R.string.dialog_teacher), old?.teacher, new?.teacher)
}

@Composable
private fun ComparisonLine(label: String, before: String?, after: String?, heading: Boolean = false) {
    val style = MaterialTheme.typography.bodyMedium
    val colors = MaterialTheme.colorScheme
    val ink = LocalContentColor.current
    val highlight = !heading && before != after && !after.isNullOrBlank()
    if (!heading) HorizontalDivider(color = colors.outlineVariant.copy(alpha = .6f))
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, Modifier.width(40.dp), color = ink.copy(alpha = .78f), style = style)
        Text(before.orEmpty().ifBlank { "—" }, Modifier.weight(1f), textAlign = TextAlign.Center,
            style = style, fontWeight = if (heading) FontWeight.SemiBold else FontWeight.Normal)
        Text(after.orEmpty().ifBlank { "—" }, Modifier.weight(1f), textAlign = TextAlign.Center,
            style = style, fontWeight = if (highlight || heading) FontWeight.SemiBold else FontWeight.Normal,
            color = if (highlight) lerp(colors.primary, ink, .25f) else ink)
    }
}

@Composable
internal fun sourceChangeSummary(rows: List<PendingChangeRow>): String = buildList {
    rows.count { it.kind == PendingChangeKind.LESSON_MOVED }.takeIf { it > 0 }?.let { add(stringResource(R.string.timetable_diff_moved_count, it)) }
    rows.count { it.kind == PendingChangeKind.LESSON_REMOVED }.takeIf { it > 0 }?.let { add(stringResource(R.string.timetable_diff_removed_count, it)) }
    rows.count { it.kind == PendingChangeKind.LESSON_ADDED }.takeIf { it > 0 }?.let { add(stringResource(R.string.timetable_diff_added_count, it)) }
    rows.count { it.kind == PendingChangeKind.LESSON_DETAILS }.takeIf { it > 0 }?.let { add(stringResource(R.string.timetable_diff_details_count, it)) }
}.joinToString(" · ")
