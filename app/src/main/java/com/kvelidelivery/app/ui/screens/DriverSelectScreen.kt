package com.kvelidelivery.app.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.kvelidelivery.app.R
import com.kvelidelivery.app.data.Driver
import com.kvelidelivery.app.data.EmployeeStore
import com.kvelidelivery.app.data.SlotMode
import com.kvelidelivery.app.ui.theme.PrimaryBlue
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DriverSelectScreen(
    todayDate: String,
    timeSlots: List<String>,
    slotMode: SlotMode,
    onSlotModeChange: (SlotMode) -> Unit,
    onSelect: (Driver) -> Unit,
    onOpenStatistics: () -> Unit = {},
    employeeBaseCount: Int = 0,
    baseMessage: String? = null,
    onSaveEmployeeBase: (() -> Unit)? = null,
    onImportEmployeeBase: (() -> Unit)? = null,
    onViewEmployeeBase: (() -> List<EmployeeStore.EmployeeRecord>)? = null,
    onDismissBaseMessage: (() -> Unit)? = null
) {
    var showBaseDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF253B9B), Color(0xFF5368F7), Color(0xFF7488FF))
                    )
                )
                .statusBarsPadding()
                .padding(horizontal = 22.dp, vertical = 18.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(19.dp),
                    color = Color(0xFFFFFDF7),
                    shadowElevation = 5.dp
                ) {
                    Image(
                        painter = painterResource(R.drawable.logo_kveli),
                        contentDescription = "Квели",
                        modifier = Modifier.size(66.dp).padding(3.dp),
                        contentScale = ContentScale.Fit
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        "Развоз Квели",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
                Spacer(Modifier.weight(1f))
                Surface(
                    color = Color.White.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(50)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Schedule, null, tint = Color.White, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            todayDate,
                            color = Color.White,
                            fontSize = 10.sp,
                            lineHeight = 12.sp,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
            Spacer(Modifier.height(22.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Планирование развоза",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.weight(1f)
                )
                Surface(color = Color.White.copy(alpha = 0.16f), shape = CircleShape) {
                    IconButton(onClick = onOpenStatistics, modifier = Modifier.size(40.dp)) {
                        Icon(Icons.Rounded.PieChart, contentDescription = "Статистика развоза", tint = Color.White)
                    }
                }
            }
            Spacer(Modifier.height(5.dp))
            Text(
                "Выбери водителя, время и подготовь список",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.78f)
            )
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Schedule, null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(7.dp))
                Text(
                    "Время развоза · ${timeSlots.joinToString(" / ")}",
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White.copy(alpha = 0.95f)
                )
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 22.dp)
        ) {
            Text(
                "ВРЕМЯ РАЗВОЗА",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = slotMode == SlotMode.UNTIL_23,
                    onClick = { onSlotModeChange(SlotMode.UNTIL_23) },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = PrimaryBlue,
                        activeContentColor = Color.White
                    )
                ) {
                    Text("до 23:00", style = MaterialTheme.typography.labelMedium)
                }
                SegmentedButton(
                    selected = slotMode == SlotMode.AUTO,
                    onClick = { onSlotModeChange(SlotMode.AUTO) },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = PrimaryBlue,
                        activeContentColor = Color.White
                    )
                ) {
                    Text("Авто", style = MaterialTheme.typography.labelMedium)
                }
                SegmentedButton(
                    selected = slotMode == SlotMode.UNTIL_01,
                    onClick = { onSlotModeChange(SlotMode.UNTIL_01) },
                    shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = PrimaryBlue,
                        activeContentColor = Color.White
                    )
                ) {
                    Text("до 01:00", style = MaterialTheme.typography.labelMedium)
                }
            }

            Spacer(Modifier.height(20.dp))

            Text(
                "Кто сегодня за рулем?",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 8.dp, bottom = 14.dp)
            )

            Driver.entries.forEach { driver ->
                DriverCard(driver = driver, onClick = { onSelect(driver) })
                Spacer(Modifier.height(10.dp))
            }

            if (onSaveEmployeeBase != null || onImportEmployeeBase != null || onViewEmployeeBase != null) {
                Spacer(Modifier.height(16.dp))
                Text(
                    "База сотрудников ($employeeBaseCount записей)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(bottom = 10.dp)
                )
                if (onViewEmployeeBase != null) {
                    OutlinedButton(
                        onClick = { showBaseDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Посмотреть")
                    }
                    Spacer(Modifier.height(8.dp))
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    if (onSaveEmployeeBase != null) {
                        OutlinedButton(
                            onClick = onSaveEmployeeBase,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            enabled = employeeBaseCount > 0
                        ) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Скачать")
                        }
                    }
                    if (onSaveEmployeeBase != null && onImportEmployeeBase != null) {
                        Spacer(Modifier.width(8.dp))
                    }
                    if (onImportEmployeeBase != null) {
                        Button(
                            onClick = onImportEmployeeBase,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = PrimaryBlue)
                        ) {
                            Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Загрузить")
                        }
                    }
                }
                if (baseMessage != null) {
                    Spacer(Modifier.height(10.dp))
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = PrimaryBlue.copy(alpha = 0.1f)
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                baseMessage,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            if (onDismissBaseMessage != null) {
                                TextButton(onClick = onDismissBaseMessage) {
                                    Text("OK")
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    if (showBaseDialog && onViewEmployeeBase != null) {
        val records = remember(showBaseDialog) { onViewEmployeeBase.invoke() }
        val dateFmt = SimpleDateFormat("dd.MM.yyyy · HH:mm", Locale.getDefault())

        Dialog(onDismissRequest = { showBaseDialog = false }) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.9f),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, top = 16.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "База сотрудников (${records.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { showBaseDialog = false }) {
                            Text("Закрыть")
                        }
                    }
                    if (records.isEmpty()) {
                        Text(
                            "База пуста",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(24.dp)
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(horizontal = 16.dp)
                        ) {
                            itemsIndexed(records) { index, r ->
                                Card(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp),
                                    shape = RoundedCornerShape(14.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                    )
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        BaseFieldRow("№", (index + 1).toString())
                                        r.name?.let { BaseFieldRow("Имя", it) }
                                        r.role?.let { BaseFieldRow("Роль", it) }
                                        BaseFieldRow("Адрес", r.address)
                                        r.district?.let { BaseFieldRow("Район", it) }
                                        if (r.addedAt > 0) {
                                            BaseFieldRow("Добавлено", dateFmt.format(Date(r.addedAt)))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DriverCard(driver: Driver, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().animateContentSize(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 17.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .background(
                        PrimaryBlue.copy(alpha = 0.11f),
                        RoundedCornerShape(17.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.DirectionsCar,
                    contentDescription = null,
                    tint = PrimaryBlue,
                    modifier = Modifier.size(26.dp)
                )
            }
            Spacer(Modifier.width(15.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    driver.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    driver.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Surface(
                shape = CircleShape,
                color = PrimaryBlue.copy(alpha = 0.09f)
            ) {
                Text(
                    text = driver.number.toString(),
                    color = PrimaryBlue,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp)
                )
            }
        }
    }
}

@Composable
private fun BaseFieldRow(label: String, value: String) {
    Row(modifier = Modifier.padding(vertical = 1.dp)) {
        Text(
            "$label: ",
            style = MaterialTheme.typography.bodySmall,
            color = PrimaryBlue,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}