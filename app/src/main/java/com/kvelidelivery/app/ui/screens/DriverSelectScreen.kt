package com.kvelidelivery.app.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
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
import com.kvelidelivery.app.cloud.CloudApi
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
    onDismissBaseMessage: (() -> Unit)? = null,
    slotStatuses: List<CloudApi.DriverSlot> = emptyList(),
    driverSelectionError: String? = null,
    onDismissDriverSelectionError: () -> Unit = {},
    driverSelectionLoading: Boolean = false,
    loadingDriverNumber: Int? = null,
    cloudStatus: String? = null,
    sharedBoardEnabled: Boolean = true,
    developerInvisibleEnabled: Boolean = false,
    onSharedBoardEnabledChange: (Boolean) -> Unit = {},
    allowOperationalActions: Boolean = true,
    onDeveloperMode: (() -> Unit)? = null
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

            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.62f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Общий список", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (sharedBoardEnabled) "Список синхронизируется" else "Список этого устройства",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = sharedBoardEnabled,
                        onCheckedChange = onSharedBoardEnabledChange
                    )
                }
            }
            Spacer(Modifier.height(16.dp))

            if (cloudStatus != null) {
                val connecting = cloudStatus.contains("подключаемся", ignoreCase = true) ||
                    cloudStatus.contains("загружаем", ignoreCase = true)
                val developerConnected = cloudStatus.contains("инвиз разработчика", ignoreCase = true) &&
                    !cloudStatus.contains("нет связи", ignoreCase = true) &&
                    !cloudStatus.contains("нет соединения", ignoreCase = true)
                val connected = cloudStatus.contains("подключено", ignoreCase = true) ||
                    cloudStatus.contains("синхронизация", ignoreCase = true) ||
                    cloudStatus.contains("подключено к базе", ignoreCase = true) || developerConnected
                val waitingForSlot = cloudStatus.contains("выберите свободное", ignoreCase = true)
                val localBoardMode = cloudStatus.contains("локальный список", ignoreCase = true) ||
                    cloudStatus.contains("локальный список", ignoreCase = true)
                val statusTitle = when {
                    connecting -> "Подключаемся"
                    connected -> "Подключено"
                    else -> "Нет подключения"
                }
                val statusSubtitle = when {
                    connecting -> "Загружаем актуальный общий список"
                    connected && developerConnected -> "Общий список · режим разработчика"
                    connected && localBoardMode && cloudStatus.contains("выберите водителя", ignoreCase = true) -> "Выберите водителя · локальный список"
                    connected && localBoardMode -> "локальный список"
                    connected && waitingForSlot -> "Выберите свободное рабочее место"
                    connected -> "Общий список синхронизируется"
                    localBoardMode -> "локальный список хранится на устройстве"
                    else -> "Изменения будут отправлены при восстановлении связи"
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(statusTitle, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                        Text(statusSubtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            TimedMessage(
                message = driverSelectionError,
                tone = if (driverSelectionError?.contains("автоматически закрыта", ignoreCase = true) == true) {
                    MessageTone.Success
                } else MessageTone.Error,
                modifier = Modifier.padding(bottom = 10.dp),
                onDismiss = onDismissDriverSelectionError
            )
            Spacer(Modifier.height(8.dp))

            Text(
                "Кто сегодня за рулем?",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 8.dp, bottom = 14.dp)
            )

            Driver.entries.forEach { driver ->
                val status = slotStatuses.firstOrNull { it.number == driver.number }
                DriverCard(
                    driver = driver,
                    status = status,
                    onClick = { onSelect(driver) },
                    enabled = !driverSelectionLoading && (developerInvisibleEnabled || status == null || !status.occupied || status.isMine),
                    isLoading = driverSelectionLoading && loadingDriverNumber == driver.number,
                    sharedBoardEnabled = sharedBoardEnabled,
                    developerInvisibleEnabled = developerInvisibleEnabled
                )
                Spacer(Modifier.height(10.dp))
            }
            TimedMessage(
                message = if (!developerInvisibleEnabled && slotStatuses.size == 3 && slotStatuses.all { it.occupied && !it.isMine }) {
                    "Все рабочие места заняты. Доступ будет, когда кто-то завершит развоз или место освободит разработчик."
                } else null,
                tone = MessageTone.Warning,
                autoDismiss = false
            )
            if (onSaveEmployeeBase != null || onImportEmployeeBase != null || onViewEmployeeBase != null) {
                Spacer(Modifier.height(16.dp))
                Text(
                    "${if (sharedBoardEnabled) "Общая" else "Локальная"} база сотрудников ($employeeBaseCount записей)",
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
                TimedMessage(
                    message = baseMessage,
                    tone = messageToneForText(baseMessage),
                    modifier = Modifier.padding(top = 10.dp),
                    onDismiss = { onDismissBaseMessage?.invoke() }
                )
            }

            if (onDeveloperMode != null) {
                TextButton(onClick = onDeveloperMode, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.AdminPanelSettings, null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(7.dp))
                    Text("Режим разработчика")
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
                            "${if (sharedBoardEnabled) "Общая" else "Локальная"} база сотрудников (${records.size})",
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
private fun DriverCard(
    driver: Driver,
    status: CloudApi.DriverSlot? = null,
    onClick: () -> Unit,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    sharedBoardEnabled: Boolean = true,
    developerInvisibleEnabled: Boolean = false
) {
    Card(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().then(
            if (sharedBoardEnabled) {
                Modifier.animateContentSize(tween(360, easing = FastOutSlowInEasing))
            } else {
                Modifier.animateContentSize()
            }
        ),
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
                if (isLoading) {
                    Text(
                        "Подключаемся к общему списку…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                } else if (status?.occupied == true) {
                    Text(
                        when {
                            developerInvisibleEnabled -> "Занят · доступен инвиз"
                            status.isMine -> "Занят вами"
                            else -> "Занят · ${status.displayName ?: "другой водитель"}"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (developerInvisibleEnabled) MaterialTheme.colorScheme.primary
                            else if (status.isMine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold
                    )
                    status.deviceModel?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                } else if (status != null) {
                    Text("Свободен", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
            }
            Surface(
                shape = CircleShape,
                color = if (status?.occupied == true && !status.isMine) MaterialTheme.colorScheme.errorContainer else PrimaryBlue.copy(alpha = 0.09f)
            ) {
                Box(modifier = Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                    if (isLoading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(21.dp),
                            strokeWidth = 2.dp,
                            color = PrimaryBlue
                        )
                    } else {
                        Text(
                            text = driver.number.toString(),
                            color = if (status?.occupied == true && !status.isMine) MaterialTheme.colorScheme.error else PrimaryBlue,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                    }
                }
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