package com.kvelidelivery.app.ui.screens

import android.app.DatePickerDialog
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kvelidelivery.app.cloud.BusinessDayClock
import com.kvelidelivery.app.data.AddressData
import com.kvelidelivery.app.data.DeliveryStatsStore
import com.kvelidelivery.app.ui.theme.PrimaryBlue
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.max

private enum class StatsPeriod(val title: String) {
    TODAY("Сегодня"),
    WEEK("7 дней"),
    MONTH("30 дней"),
    THIS_MONTH("Этот месяц"),
    ALL("Все время"),
    CUSTOM("Свой период")
}

private data class TrendPoint(val label: String, val people: Int)
private data class TrendSeries(val points: List<TrendPoint>, val groupingLabel: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatisticsScreen(
    onBack: () -> Unit,
    scopeLabel: String,
    dataRevision: Long,
    loadAnalytics: (Long?, Long?) -> DeliveryStatsStore.Analytics
) {
    val context = LocalContext.current
    val today = remember { LocalDate.now(BusinessDayClock.zoneId) }
    var period by remember { mutableStateOf(StatsPeriod.TODAY) }
    var customFrom by remember { mutableStateOf(today.minusDays(6)) }
    var customTo by remember { mutableStateOf(today) }

    val range = when (period) {
        StatsPeriod.TODAY -> today to today
        StatsPeriod.WEEK -> today.minusDays(6) to today
        StatsPeriod.MONTH -> today.minusDays(29) to today
        StatsPeriod.THIS_MONTH -> today.withDayOfMonth(1) to today
        StatsPeriod.ALL -> null
        StatsPeriod.CUSTOM -> if (customFrom <= customTo) customFrom to customTo else customTo to customFrom
    }
    val startMillis = range?.first?.atStartOfDay(BusinessDayClock.zoneId)?.toInstant()?.toEpochMilli()
    val endExclusiveMillis = range?.second?.plusDays(1)?.atStartOfDay(BusinessDayClock.zoneId)?.toInstant()?.toEpochMilli()
    val analytics = remember(startMillis, endExclusiveMillis, scopeLabel, dataRevision) {
        loadAnalytics(startMillis, endExclusiveMillis)
    }
    val dateFormatter = remember { DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale("ru")) }
    val trend = remember(analytics.daily, range) { buildTrendSeries(analytics.daily, range) }
    val trendSubtitle = when (period) {
        StatsPeriod.TODAY -> "Людей за сегодня"
        StatsPeriod.WEEK -> "Людей за 7 дней · ${trend.groupingLabel}"
        StatsPeriod.MONTH -> "Людей за 30 дней · ${trend.groupingLabel}"
        StatsPeriod.THIS_MONTH -> "Людей за этот месяц · ${trend.groupingLabel}"
        StatsPeriod.ALL -> "Людей за все время · ${trend.groupingLabel}"
        StatsPeriod.CUSTOM -> "Людей за выбранный период · ${trend.groupingLabel}"
    }

    fun showDatePicker(initial: LocalDate, onSelected: (LocalDate) -> Unit) {
        DatePickerDialog(
            context,
            { _, year, month, day -> onSelected(LocalDate.of(year, month + 1, day)) },
            initial.year,
            initial.monthValue - 1,
            initial.dayOfMonth
        ).show()
    }

    val driverValues = listOf(
        "Водитель №1" to analytics.driver1,
        "Водитель №2" to analytics.driver2,
        "Водитель №3" to analytics.driver3
    )
    val roleValues = remember(analytics.roles) { roleDisplayCounts(analytics.roles) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Rounded.ArrowBack, contentDescription = "Назад")
                    }
                },
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text("Статистика развоза", fontWeight = FontWeight.Bold)
                        Text(
                            range?.let { "${it.first.format(dateFormatter)} — ${it.second.format(dateFormatter)}" } ?: "За все время",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).background(MaterialTheme.colorScheme.background),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Период",
                        modifier = Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        StatsPeriod.entries.forEach { option ->
                            FilterChip(
                                selected = period == option,
                                onClick = { period = option },
                                label = { Text(option.title) }
                            )
                        }
                    }
                    if (period == StatsPeriod.CUSTOM) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { showDatePicker(customFrom) { customFrom = it } },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Rounded.CalendarMonth, null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("С ${customFrom.format(dateFormatter)}", maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = { showDatePicker(customTo) { customTo = it } },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Rounded.CalendarMonth, null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("По ${customTo.format(dateFormatter)}", maxLines = 1)
                            }
                        }
                    }
                    Text(
                        scopeLabel,
                        modifier = Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    MetricCard(
                        modifier = Modifier.weight(1f),
                        icon = { Icon(Icons.Rounded.Route, null, tint = PrimaryBlue) },
                        value = analytics.uniqueLists.toString(),
                        label = "Списков"
                    )
                    MetricCard(
                        modifier = Modifier.weight(1f),
                        icon = { Icon(Icons.Rounded.Groups, null, tint = Color(0xFF168A76)) },
                        value = analytics.totalPeople.toString(),
                        label = "Людей в списках"
                    )
                }
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    MetricCard(
                        modifier = Modifier.weight(1f),
                        icon = { Icon(Icons.Rounded.TrendingUp, null, tint = Color(0xFFB36B16)) },
                        value = formatDecimal(analytics.averagePeoplePerList),
                        label = "В среднем в списке"
                    )
                    MetricCard(
                        modifier = Modifier.weight(1f),
                        icon = { Icon(Icons.Rounded.CalendarMonth, null, tint = Color(0xFF7255B8)) },
                        value = analytics.activeDays.toString(),
                        label = "Активных дней"
                    )
                }
            }

            item {
                ChartCard(
                    title = "Динамика",
                    subtitle = trendSubtitle
                ) {
                    if (trend.points.isEmpty()) {
                        EmptyChartMessage("За выбранный период данных нет")
                    } else {
                        DailyBarChart(trend.points)
                        Text(
                            "В активный день в среднем ${formatDecimal(analytics.averagePeoplePerDay)} чел.",
                            modifier = Modifier.fillMaxWidth(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            item {
                ChartCard(title = "Нагрузка водителей", subtitle = "Активные люди, не отмеченные выполненными") {
                    val assigned = analytics.assignedPeople
                    if (assigned == 0) {
                        EmptyChartMessage("Нет распределенных людей")
                    } else {
                        HorizontalBars(
                            values = driverValues,
                            colors = driverValues.indices.map { chartColor(it) },
                            denominator = assigned
                        )
                    }
                    if (analytics.unassignedPeople > 0) {
                        Text(
                            "Без водителя: ${analytics.unassignedPeople}",
                            modifier = Modifier.fillMaxWidth(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            item {
                ChartCard(title = "Районы", subtitle = "Распределение людей по районам") {
                    val districtValues = districtDisplayCounts(analytics.districts, analytics.totalPeople)
                    if (districtValues.isEmpty() || districtValues.sumOf { it.second } == 0) {
                        EmptyChartMessage("Нет данных по районам")
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            DonutChart(
                                districtValues.map { it.second },
                                Modifier.size(124.dp),
                                centerCaption = "чел."
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                districtValues.forEachIndexed { index, (name, value) ->
                                    LegendLine(name, value, analytics.totalPeople, chartColor(index))
                                }
                            }
                        }
                    }
                }
            }

            item {
                ChartCard(title = "Время развоза", subtitle = "Когда люди ожидают развоз") {
                    val slotValues = timeSlotDisplayCounts(analytics.timeSlots)
                    HorizontalBars(
                        values = slotValues,
                        colors = slotValues.indices.map { chartColor(it) },
                        denominator = analytics.totalPeople
                    )
                }
            }

            item {
                ChartCard(title = "Роли сотрудников", subtitle = "Все роли в списках") {
                    if (roleValues.isEmpty()) {
                        EmptyChartMessage("Нет данных по ролям")
                    } else {
                        HorizontalBars(
                            roleValues,
                            roleValues.indices.map { chartColor(it + 1) },
                            analytics.totalPeople
                        )
                    }
                }
            }

            item {
                ChartCard(title = "Проверка данных", subtitle = "Что требует внимания") {
                    QualityRow("Без района", analytics.unknownDistrictPeople)
                    Divider(color = MaterialTheme.colorScheme.outlineVariant)
                    QualityRow("Без роли", analytics.unknownRolePeople)
                    Divider(color = MaterialTheme.colorScheme.outlineVariant)
                    QualityRow("Без водителя", analytics.unassignedPeople)
                    Divider(color = MaterialTheme.colorScheme.outlineVariant)
                    QualityRow("Выполнено", analytics.checkedPeople)
                }
            }

            item {
                ChartCard(title = "Рекорд списка", subtitle = "Самый большой развоз за период") {
                    if (analytics.uniqueLists == 0) {
                        EmptyChartMessage("Пока нет обработанных списков")
                    } else {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                "${analytics.largestList} чел.",
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold,
                                textAlign = TextAlign.Center
                            )
                            analytics.largestListDate?.let { timestamp ->
                                val date = LocalDate.ofEpochDay(InstantDate.epochDay(timestamp))
                                Text(
                                    date.format(dateFormatter),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    "Одинаковый список учитывается один раз за календарный день. Повторная обработка обновляет данные, но не увеличивает количество.",
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun MetricCard(
    modifier: Modifier,
    icon: @Composable () -> Unit,
    value: String,
    label: String
) {
    Card(
        modifier = modifier.animateContentSize(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { icon() }
            AnimatedContent(targetState = value, label = "metric_value") { animatedValue ->
                Text(
                    animatedValue,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            }
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun ChartCard(
    title: String,
    subtitle: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(17.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    title,
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle,
                        modifier = Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
            content()
        }
    }
}

@Composable
private fun EmptyChartMessage(message: String) {
    Text(
        message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        textAlign = TextAlign.Center
    )
}

@Composable
private fun HorizontalBars(
    values: List<Pair<String, Int>>,
    colors: List<Color>,
    denominator: Int = values.sumOf { it.second }
) {
    val maxValue = max(1, values.maxOfOrNull { it.second } ?: 0)
    Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
        values.forEachIndexed { index, (label, value) ->
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                        maxLines = 2
                    )
                    CountPercentLabel(value = value, denominator = denominator)
                }
                val targetFraction = (value.toFloat() / maxValue).coerceIn(0f, 1f)
                val animatedFraction by androidx.compose.animation.core.animateFloatAsState(
                    targetValue = targetFraction,
                    animationSpec = tween(520, easing = FastOutSlowInEasing),
                    label = "stat_bar"
                )
                Box(
                    modifier = Modifier.fillMaxWidth().height(9.dp)
                        .background(MaterialTheme.colorScheme.surfaceVariant, CircleShape)
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth(animatedFraction).fillMaxHeight()
                            .background(colors.getOrElse(index) { chartColor(index) }, CircleShape)
                    )
                }
            }
        }
    }
}

@Composable
private fun DonutChart(
    values: List<Int>,
    modifier: Modifier = Modifier,
    centerCaption: String = "чел."
) {
    val total = values.sum()
    val progress = remember(values) { Animatable(0f) }
    LaunchedEffect(values) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(720, easing = FastOutSlowInEasing))
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            if (total > 0) {
                var start = -90f
                values.forEachIndexed { index, value ->
                    val sweep = value.toFloat() / total * 360f * progress.value
                    if (sweep > 0f) {
                        drawArc(
                            color = chartColor(index),
                            startAngle = start,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = Offset(13.dp.toPx(), 13.dp.toPx()),
                            size = Size(size.width - 26.dp.toPx(), size.height - 26.dp.toPx()),
                            style = Stroke(width = 22.dp.toPx(), cap = StrokeCap.Butt)
                        )
                    }
                    start += value.toFloat() / total * 360f * progress.value
                }
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(total.toString(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(centerCaption, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun LegendLine(label: String, value: Int, total: Int, color: Color) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            softWrap = false
        )
        CountPercentLabel(value = value, denominator = total)
    }
}

@Composable
private fun CountPercentLabel(value: Int, denominator: Int) {
    val share = if (denominator <= 0) 0 else (value * 100f / denominator).toInt().coerceIn(0, 100)
    val style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")

    val countColumnWidth = 36.dp
    val gapBeforeDot = 10.dp
    val gapAfterDot = 6.dp
    val dotSize = 5.dp
    val percentColumnWidth = 36.dp

    val percentText = when {
        share >= 100 -> "$share%"
        share >= 10 -> "\u2007$share%"
        else -> "\u2007\u2007$share%"
    }

    Row(
        modifier = Modifier.width(countColumnWidth + gapBeforeDot + dotSize + gapAfterDot + percentColumnWidth),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.width(countColumnWidth).height(24.dp),
            contentAlignment = Alignment.CenterEnd
        ) {
            Text(
                value.toString(),
                style = style,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.End,
                maxLines = 1,
                softWrap = false
            )
        }
        Spacer(Modifier.width(gapBeforeDot))
        Box(
            modifier = Modifier.size(dotSize),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(dotSize)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant, CircleShape)
            )
        }
        Spacer(Modifier.width(gapAfterDot))
        Box(
            modifier = Modifier.width(percentColumnWidth).height(24.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Text(
                percentText,
                style = style,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Start,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun DailyBarChart(points: List<TrendPoint>) {
    val maxValue = max(1, points.maxOfOrNull { it.people } ?: 0)
    val progress = remember(points) { Animatable(0f) }
    LaunchedEffect(points) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(650, easing = FastOutSlowInEasing))
    }
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val step = (points.size / 5f).let { kotlin.math.ceil(it).toInt().coerceAtLeast(1) }
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Canvas(Modifier.fillMaxWidth().height(126.dp)) {
            val left = 4.dp.toPx()
            val right = size.width - 4.dp.toPx()
            val top = 8.dp.toPx()
            val bottom = size.height - 4.dp.toPx()
            val chartHeight = bottom - top
            for (line in 0..3) {
                val y = top + chartHeight * line / 3f
                drawLine(gridColor, Offset(left, y), Offset(right, y), strokeWidth = 1.dp.toPx())
            }
            val slotWidth = (right - left) / points.size.coerceAtLeast(1)
            val barWidth = (slotWidth * 0.54f).coerceAtMost(26.dp.toPx())
            points.forEachIndexed { index, point ->
                val barHeight = chartHeight * point.people.toFloat() / maxValue * progress.value
                val x = left + slotWidth * index + (slotWidth - barWidth) / 2f
                if (point.people > 0) {
                    drawRoundRect(
                        color = chartColor(0),
                        topLeft = Offset(x, bottom - barHeight),
                        size = Size(barWidth, barHeight.coerceAtLeast(2.dp.toPx())),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(5.dp.toPx(), 5.dp.toPx())
                    )
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            points.forEachIndexed { index, point ->
                val showLabel = index % step == 0 || index == points.lastIndex
                Text(
                    if (showLabel) point.label else "",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun QualityRow(label: String, value: Int) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(
            value.toString(),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = if (value > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
        )
    }
}

private fun buildTrendSeries(
    daily: List<DeliveryStatsStore.DailyPoint>,
    range: Pair<LocalDate, LocalDate>?
): TrendSeries {
    if (daily.isEmpty()) return TrendSeries(emptyList(), "по дням")
    val first = range?.first ?: daily.minOf { it.date }
    val last = range?.second ?: daily.maxOf { it.date }
    if (last.isBefore(first)) return TrendSeries(emptyList(), "по дням")
    val dayCount = java.time.temporal.ChronoUnit.DAYS.between(first, last).toInt() + 1
    val lookup = daily.associate { it.date to it.people }

    if (dayCount <= 31) {
        val points = (0 until dayCount).map { offset ->
            val date = first.plusDays(offset.toLong())
            TrendPoint(date.format(DateTimeFormatter.ofPattern("dd.MM", Locale("ru"))), lookup[date] ?: 0)
        }
        return TrendSeries(points, "по дням")
    }

    if (dayCount <= 120) {
        val points = mutableListOf<TrendPoint>()
        var cursor = first
        val labelFormat = DateTimeFormatter.ofPattern("dd.MM", Locale("ru"))
        while (!cursor.isAfter(last)) {
            val bucketEnd = minOf(cursor.plusDays(6), last)
            val total = lookup.entries.sumOf { (date, count) ->
                if (!date.isBefore(cursor) && !date.isAfter(bucketEnd)) count else 0
            }
            points += TrendPoint(cursor.format(labelFormat), total)
            cursor = bucketEnd.plusDays(1)
        }
        return TrendSeries(points, "по неделям")
    }

    val points = mutableListOf<TrendPoint>()
    var monthCursor = first.withDayOfMonth(1)
    val labelFormat = DateTimeFormatter.ofPattern("LLL yy", Locale("ru"))
    while (!monthCursor.isAfter(last)) {
        val monthStart = maxOf(monthCursor, first)
        val monthEnd = minOf(monthCursor.with(TemporalAdjusters.lastDayOfMonth()), last)
        val total = lookup.entries.sumOf { (date, count) ->
            if (!date.isBefore(monthStart) && !date.isAfter(monthEnd)) count else 0
        }
        points += TrendPoint(monthCursor.format(labelFormat).replaceFirstChar { it.titlecase(Locale("ru")) }, total)
        monthCursor = monthCursor.plusMonths(1)
    }
    return TrendSeries(points, "по месяцам")
}

private val knownDistrictOrder = AddressData.DISTRICTS.keys.toList() + "Без района"

private fun districtDisplayCounts(
    districts: Map<String, Int>,
    totalPeople: Int
): List<Pair<String, Int>> {
    fun canonicalDistrict(raw: String): String {
        val key = raw.trim().lowercase(Locale("ru")).replace('ё', 'е').replace(Regex("\\s+"), " ")
        return when (key) {
            "сзр" -> "СЗР"
            "юзр" -> "ЮЗР"
            "богданка" -> "БОГДАНКА"
            "центр" -> "ЦЕНТР"
            "кугеси" -> "КУГЕСИ"
            "нюр" -> "НЮР"
            "новый" -> "НОВЫЙ"
            "нчк", "нчик", "новчик" -> "НЧК"
            "", "-", "null", "unknown", "без района", "не определен", "не определён",
            "не определено", "не определённый", "не определенный", "неопределено" -> "Без района"
            else -> if (key.contains("не определ") || key.contains("неизвест")) {
                "Без района"
            } else {
                raw.trim().replaceFirstChar { it.titlecase(Locale("ru")) }
            }
        }
    }

    val counts = linkedMapOf<String, Int>()
    knownDistrictOrder.forEach { counts[it] = 0 }
    districts.forEach { (rawName, count) ->
        val name = canonicalDistrict(rawName)
        counts[name] = (counts[name] ?: 0) + count
    }

    val countedPeople = counts.values.sum()
    if (totalPeople > countedPeople) {
        counts["Без района"] = (counts["Без района"] ?: 0) + (totalPeople - countedPeople)
    }

    val knownOrder = knownDistrictOrder.withIndex().associate { it.value to it.index }
    return counts.entries
        .filter { it.value > 0 || it.key in knownDistrictOrder }
        .sortedWith(
            compareByDescending<Map.Entry<String, Int>> { it.value }
                .thenBy { knownOrder[it.key] ?: Int.MAX_VALUE }
                .thenBy { it.key.lowercase(Locale("ru")) }
        )
        .map { it.key to it.value }
}

private fun roleDisplayCounts(roles: Map<String, Int>): List<Pair<String, Int>> {
    val standardRoleOrder = listOf("офф", "офф-ран", "кух", "клин", "хост", "бар", "дост", "кар", "мен", "без роли")

    fun canonicalRole(raw: String): String {
        val key = raw.trim().lowercase(Locale("ru")).replace('ё', 'е').replace(Regex("\\s+"), " ")
        return when (key) {
            "офф", "официант", "официанты", "офики", "офис", "офисы", "офницы", "офники", "вип", "развоз", "терраса" -> "офф"
            "офф-ран", "офф ран", "раннер", "ранеры" -> "офф-ран"
            "кух", "кухня" -> "кух"
            "клин", "клининг" -> "клин"
            "хост", "хостес", "хостушки", "хосты", "милашки" -> "хост"
            "бар", "бармен", "барменчики" -> "бар"
            "дост", "доставка" -> "дост"
            "кар", "караоке", "ка" -> "кар"
            "мен", "менеджер", "менеджеры", "мен" -> "мен"
            "без роли", "не указана", "не указано", "" -> "без роли"
            else -> raw.trim()
        }
    }

    fun displayRole(code: String): String = when (code) {
        "офф" -> "Официанты (офф)"
        "офф-ран" -> "Официанты-раннеры (офф-ран)"
        "кух" -> "Кухня (кух)"
        "клин" -> "Клининг (клин)"
        "хост" -> "Хостес (хост)"
        "бар" -> "Бар (бар)"
        "дост" -> "Доставка (дост)"
        "кар" -> "Караоке (кар)"
        "мен" -> "Менеджеры (мен)"
        "без роли" -> "Без роли (—)"
        else -> {
            val label = code.replaceFirstChar { it.titlecase(Locale("ru")) }
            "$label (${code.lowercase(Locale("ru"))})"
        }
    }

    val counts = linkedMapOf<String, Int>()
    standardRoleOrder.forEach { counts[it] = 0 }
    roles.forEach { (raw, count) ->
        val code = canonicalRole(raw)
        counts[code] = (counts[code] ?: 0) + count
    }

    val order = standardRoleOrder.withIndex().associate { it.value to it.index }
    return counts.entries
        .map { displayRole(it.key) to it.value }
        .sortedWith(
            compareByDescending<Pair<String, Int>> { it.second }
                .thenBy { row ->
                    val code = counts.keys.firstOrNull { displayRole(it) == row.first }
                    order[code] ?: Int.MAX_VALUE
                }
                .thenBy { it.first.lowercase(Locale("ru")) }
        )
}

private val STANDARD_TIME_SLOTS = listOf("22:00", "23:00", "00:00", "01:00")

private fun normalizeTimeSlot(raw: String): String {
    val value = raw.trim()
    val match = Regex("^(\\d{1,2})(?::(\\d{2}))?$").matchEntire(value)
        ?: return value.ifBlank { "Без времени" }
    val hour = match.groupValues[1].toIntOrNull() ?: return value
    val minute = match.groupValues[2].ifBlank { "00" }.toIntOrNull() ?: return value
    if (hour !in 0..23 || minute !in 0..59) return value
    return String.format(Locale.ROOT, "%02d:%02d", hour, minute)
}

private fun timeSlotDisplayCounts(timeSlots: Map<String, Int>): List<Pair<String, Int>> {
    val counts = linkedMapOf<String, Int>()
    timeSlots.forEach { (raw, count) ->
        val label = normalizeTimeSlot(raw)
        counts[label] = (counts[label] ?: 0) + count
    }

    val standard = STANDARD_TIME_SLOTS.map { slot -> slot to (counts.remove(slot) ?: 0) }
    val additional = counts.entries
        .sortedWith(compareBy<Map.Entry<String, Int>> { timeSlotOrder(it.key) }.thenBy { it.key })
        .map { it.key to it.value }
    return standard + additional
}

private fun timeSlotOrder(value: String): Int {
    val hour = Regex("^(\\d{1,2}):\\d{2}$").matchEntire(value.trim())?.groupValues?.getOrNull(1)?.toIntOrNull()
    return when (hour) {
        22 -> 0
        23 -> 1
        0 -> 2
        1 -> 3
        null -> 5
        else -> 4 + hour
    }
}

private fun formatDecimal(value: Double): String = String.format(Locale("ru"), "%.1f", value)

private val statisticsChartPalette = listOf(
    Color(0xFF536DFE), 
    Color(0xFF16A085), 
    Color(0xFFFFA23A), 
    Color(0xFF8A63D2), 
    Color(0xFFE36A7A), 
    Color(0xFF2496C7), 
    Color(0xFFB7C94D), 
    Color(0xFFD45A9E), 
    Color(0xFF6DAB59),
    Color(0xFFB28A45),
    Color(0xFF8F9FE0),
    Color(0xFFB66B86)  
)

private fun chartColor(index: Int): Color {
    val safeIndex = index.coerceAtLeast(0)
    statisticsChartPalette.getOrNull(safeIndex)?.let { return it }

    val hue = ((safeIndex - statisticsChartPalette.size) * 137.508f + 29f) % 360f
    return hsvChartColor(hue, saturation = 0.72f, value = 0.96f)
}

private fun hsvChartColor(hue: Float, saturation: Float, value: Float): Color {
    val chroma = value * saturation
    val sector = hue / 60f
    val x = chroma * (1f - kotlin.math.abs(sector % 2f - 1f))
    val (red, green, blue) = when {
        hue < 60f -> Triple(chroma, x, 0f)
        hue < 120f -> Triple(x, chroma, 0f)
        hue < 180f -> Triple(0f, chroma, x)
        hue < 240f -> Triple(0f, x, chroma)
        hue < 300f -> Triple(x, 0f, chroma)
        else -> Triple(chroma, 0f, x)
    }
    val match = value - chroma
    return Color(red + match, green + match, blue + match)
}

private object InstantDate {
    fun epochDay(timestamp: Long): Long = java.time.Instant.ofEpochMilli(timestamp)
        .atZone(BusinessDayClock.zoneId).toLocalDate().toEpochDay()
}
