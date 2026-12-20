package com.kvelidelivery.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Map
import com.kvelidelivery.app.cloud.CloudApi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kvelidelivery.app.data.Driver
import com.kvelidelivery.app.data.Person
import com.kvelidelivery.app.data.TimeSlotGroup
import com.kvelidelivery.app.ui.theme.AccentGreen
import com.kvelidelivery.app.ui.theme.PrimaryBlue
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ResultScreen(
    selectedDriver: Driver,
    todayDate: String,
    timeSlots: List<String>,
    structured: List<TimeSlotGroup>,
    undefinedPeople: List<Person>,
    onOpenStatistics: () -> Unit,
    onToggleDelivered: (String) -> Unit,
    onMoveToDriver: (String, Driver) -> Unit,
    onMoveToDistrict: (String, String) -> Unit,
    onMoveToTimeSlot: (String, String) -> Unit,
    onReorder: (String, Int) -> Unit,
    onUpdatePerson: (String, String?, String, String?, String?, String) -> Unit,
    onAddPerson: (String?, String, String?, String?, String) -> Unit,
    onFinish: () -> Unit,
    cloudStatus: String? = null,
    sharedBoardEnabled: Boolean = true,
    errorMessage: String? = null,
    onDismissErrorMessage: () -> Unit = {},
    liveLocations: List<CloudApi.DriverLocation> = emptyList(),
    locationSharingStatus: String = "",
    onOpenLiveMap: () -> Unit = {},
    onRefreshLiveMap: () -> Unit = {},
    onCorrectOriginalList: () -> Unit = {},
    canCorrectOriginalList: Boolean = false,
    developerImpersonation: Boolean = false
) {
    var viewedDriver by remember { mutableStateOf(selectedDriver) }
    var movePerson by remember { mutableStateOf<Person?>(null) }
    var reorderPersonId by remember { mutableStateOf<String?>(null) }
    var editPerson by remember { mutableStateOf<Person?>(null) }
    var showAddPerson by remember { mutableStateOf(false) }
    var showFinishConfirmation by remember { mutableStateOf(false) }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    val driverTotals = remember(structured) {
        val totals = mutableMapOf<Driver, Int>()
        Driver.entries.forEach { totals[it] = 0 }
        structured.forEach { slotGroup ->
            slotGroup.drivers.forEach { section ->
                totals[section.driver] = (totals[section.driver] ?: 0) + section.totalCount
            }
        }
        totals
    }
    val selectedDriverPeople = remember(structured, viewedDriver) {
        structured.flatMap { slot ->
            slot.drivers
                .filter { it.driver == viewedDriver }
                .flatMap { section -> section.districts.flatMap { it.people } }
        }
    }
    val selectedDriverTotal = selectedDriverPeople.size
    val totalPeopleCount = remember(structured, undefinedPeople) {
        structured.flatMap { slot ->
            slot.drivers.flatMap { section -> section.districts.flatMap { it.people } }
        }.size + undefinedPeople.size
    }
    val selectedDriverDelivered = selectedDriverPeople.count { it.isDelivered }
    val selectedDriverRemaining = selectedDriverTotal - selectedDriverDelivered
    val completion = if (selectedDriverTotal == 0) 0f else selectedDriverDelivered.toFloat() / selectedDriverTotal


    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text("Твой список", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(todayDate, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!sharedBoardEnabled) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(
                                    Icons.Rounded.CloudOff,
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "Локальный список · только на устройстве",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else if (!cloudStatus.isNullOrBlank()) {
                            val connected = cloudStatus.contains("подключено", ignoreCase = true) ||
                                cloudStatus.contains("актуальна", ignoreCase = true) ||
                                cloudStatus.contains("синхронизация", ignoreCase = true) ||
                                cloudStatus.contains("синхронизирован", ignoreCase = true) ||
                                (developerImpersonation && cloudStatus.contains("инвиз разработчика", ignoreCase = true) &&
                                    !cloudStatus.contains("нет связи", ignoreCase = true))
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(
                                    if (connected) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp),
                                    tint = if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                )
                                Text(
                                    if (developerImpersonation && connected) "Общий список · режим разработчика"
                                    else if (connected) "Общий список · автообновление"
                                    else "Нет связи · локальное сохранение",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenLiveMap) {
                        Icon(Icons.Rounded.Map, contentDescription = "Карта водителей")
                    }
                    IconButton(onClick = onOpenStatistics) {
                        Icon(Icons.Rounded.PieChart, contentDescription = "Статистика")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background)
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showAddPerson = true },
                containerColor = PrimaryBlue,
                contentColor = Color.White
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "Добавить человека")
            }
        },
        bottomBar = {
            Surface(
                shadowElevation = 8.dp,
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.navigationBarsPadding()
            ) {
                Button(
                    onClick = { showFinishConfirmation = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .height(52.dp),
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentGreen)
                ) {
                    Icon(Icons.Rounded.Flag, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Завершить развоз",
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.background),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "shared-board-error") {
                TimedMessage(
                    message = if (sharedBoardEnabled) errorMessage else null,
                    tone = MessageTone.Error,
                    onDismiss = onDismissErrorMessage
                )
            }
            item {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(24.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "ТВОЙ СПИСОК",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f),
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.3.sp
                                )
                                Text(
                                    viewedDriver.title,
                                    style = MaterialTheme.typography.headlineSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    "Время развоза · ${timeSlots.joinToString(" / ")}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                            ) {
                                Icon(
                                    Icons.Rounded.DirectionsCar,
                                    null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(15.dp).size(30.dp)
                                )
                            }
                        }
                        LinearProgressIndicator(
                            progress = completion,
                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                            color = MaterialTheme.colorScheme.secondary,
                            trackColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.12f)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text("$totalPeopleCount", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer, textAlign = TextAlign.Center)
                                Text("Всего", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f), textAlign = TextAlign.Center, maxLines = 2)
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text("$selectedDriverTotal", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer, textAlign = TextAlign.Center)
                                Text("Твои", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f), textAlign = TextAlign.Center, maxLines = 2)
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text("$selectedDriverRemaining", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer, textAlign = TextAlign.Center)
                                Text("Осталось", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f), textAlign = TextAlign.Center, maxLines = 2)
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text("$selectedDriverDelivered", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.secondary, textAlign = TextAlign.Center)
                                Text("Развезено", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f), textAlign = TextAlign.Center, maxLines = 2)
                            }
                        }
                    }
                }
            }

            if (sharedBoardEnabled && canCorrectOriginalList) {
                item(key = "correct-original-list") {
                    OutlinedButton(
                        onClick = onCorrectOriginalList,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Исправить исходный список")
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Driver.entries.forEach { driver ->
                        val isSelected = viewedDriver == driver
                        val total = driverTotals[driver] ?: 0
                        FilterChip(
                            selected = isSelected,
                            onClick = { viewedDriver = driver },
                            label = {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp)
                                ) {
                                    Text(
                                        text = "Водитель ${driver.number}",
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        softWrap = false,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Text(
                                        text = "($total)",
                                        fontSize = 11.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 1,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = PrimaryBlue,
                                selectedLabelColor = Color.White
                            ),
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            structured.forEach { slotGroup ->
                val section = slotGroup.drivers.find { it.driver == viewedDriver }
                if (section != null) {
                    item(key = if (sharedBoardEnabled) "time-header-${slotGroup.time}" else null) {
                        Box(if (sharedBoardEnabled) Modifier.animateItemPlacement(tween(380, easing = FastOutSlowInEasing)) else Modifier) {
                        Text(
                            "--- ДО ${slotGroup.time} ---",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp, bottom = 4.dp),
                            textAlign = TextAlign.Center
                        )
                        }
                    }

                    item(key = if (sharedBoardEnabled) "driver-section-${slotGroup.time}-${viewedDriver.number}" else null) {
                        Box(if (sharedBoardEnabled) Modifier.animateItemPlacement(tween(420, easing = FastOutSlowInEasing)) else Modifier) {
                        DriverSectionContent(
                            section = section,
                            isSelected = section.driver == selectedDriver,
                            reorderPersonId = reorderPersonId,
                            onToggleDelivered = onToggleDelivered,
                            onMoveRequest = { movePerson = it },
                            onLongPress = { id ->
                                reorderPersonId = if (reorderPersonId == id) null else id
                            },
                            onReorder = onReorder,
                            onEditRequest = { editPerson = it }
                        )
                        }
                    }
                }
            }

            if (undefinedPeople.isNotEmpty()) {
                item {
                    Text(
                        "--- НЕОПРЕДЕЛЕНО ---",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp),
                        textAlign = TextAlign.Center
                    )
                }
                items(undefinedPeople, key = { it.id }) { person ->
                    Box(if (sharedBoardEnabled) Modifier.animateItemPlacement(tween(380, easing = FastOutSlowInEasing)) else Modifier) {
                    PersonRow(
                        person = person,
                        isReorderTarget = reorderPersonId == person.id,
                        onToggle = { onToggleDelivered(person.id) },
                        onMove = { movePerson = person },
                        onLongPress = {
                            reorderPersonId = if (reorderPersonId == person.id) null else person.id
                        },
                        onMoveUp = { onReorder(person.id, -1) },
                        onMoveDown = { onReorder(person.id, 1) },
                        onEdit = { editPerson = person }
                    )
                    }
                }
            }

            item { Spacer(Modifier.height(80.dp)) }
        }
    }

    movePerson?.let { person ->
        ModalBottomSheet(
            onDismissRequest = { movePerson = null },
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            containerColor = MaterialTheme.colorScheme.surface,
            dragHandle = { BottomSheetDefaults.DragHandle() }
        ) {
            MoveBottomSheetContent(
                person = person,
                timeSlots = timeSlots,
                onMoveToTimeSlot = {
                    onMoveToTimeSlot(person.id, it)
                    movePerson = null
                },
                onMoveToDriver = {
                    onMoveToDriver(person.id, it)
                    viewedDriver = it
                    movePerson = null
                },
                onMoveToDistrict = {
                    onMoveToDistrict(person.id, it)
                    movePerson = null
                },
                onClose = {
                    scope.launch { sheetState.hide() }.invokeOnCompletion {
                        movePerson = null
                    }
                }
            )
        }
    }

    editPerson?.let { person ->
        EditPersonDialog(
            person = person,
            timeSlots = timeSlots,
            onDismiss = { editPerson = null },
            onSave = { name, address, district, role, timeGroup ->
                onUpdatePerson(person.id, name, address, district, role, timeGroup)
                editPerson = null
                reorderPersonId = null
            }
        )
    }

    if (showAddPerson) {
        AddPersonDialog(
            timeSlots = timeSlots,
            defaultTime = timeSlots.lastOrNull() ?: "23:00",
            onDismiss = { showAddPerson = false },
            onSave = { name, address, district, role, timeGroup ->
                onAddPerson(name, address, district, role, timeGroup)
                showAddPerson = false
            }
        )
    }

    if (showFinishConfirmation) {
        AlertDialog(
            onDismissRequest = { showFinishConfirmation = false },
            icon = { Icon(Icons.Rounded.Flag, contentDescription = null, tint = AccentGreen) },
            title = { Text("Завершить развоз?") },
            text = {
                Text(
                    if (developerImpersonation) {
                        "Вы завершаете работу с общим списком в режиме разработчика. Список останется доступен водителям, а их рабочие места не будут освобождены."
                    } else if (sharedBoardEnabled) {
                        "Рабочее место освободится, но общий список сохранится. Чтобы продолжить после случайного завершения, выберите того же водителя — приложение восстановит текущий список."
                    } else {
                        "Текущий локальный список и отметки будут очищены на этом устройстве. После завершения можно будет сформировать новый список."
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { showFinishConfirmation = false; onFinish() }) {
                    Text("Завершить", color = AccentGreen)
                }
            },
            dismissButton = {
                TextButton(onClick = { showFinishConfirmation = false }) { Text("Продолжить развоз") }
            }
        )
    }
}

@Composable
private fun DriverSectionContent(
    section: com.kvelidelivery.app.data.DriverSection,
    isSelected: Boolean,
    reorderPersonId: String?,
    onToggleDelivered: (String) -> Unit,
    onMoveRequest: (Person) -> Unit,
    onLongPress: (String) -> Unit,
    onReorder: (String, Int) -> Unit,
    onEditRequest: (Person) -> Unit
) {
    val borderColor = if (isSelected) PrimaryBlue else MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .clip(RoundedCornerShape(16.dp)),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = androidx.compose.foundation.BorderStroke(if (isSelected) 1.5.dp else 1.dp, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    section.driver.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = PrimaryBlue.copy(alpha = 0.15f)
                ) {
                    Text(
                        "${section.totalCount}",
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                        fontWeight = FontWeight.Bold,
                        color = PrimaryBlue
                    )
                }
            }

            section.districts.forEach { distGroup ->
                Text(
                    "-- (${distGroup.activeCount}) ${distGroup.district} --",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
                distGroup.people.forEach { person ->
                    PersonRow(
                        person = person,
                        isReorderTarget = reorderPersonId == person.id,
                        onToggle = { onToggleDelivered(person.id) },
                        onMove = { onMoveRequest(person) },
                        onLongPress = { onLongPress(person.id) },
                        onMoveUp = { onReorder(person.id, -1) },
                        onMoveDown = { onReorder(person.id, 1) },
                        onEdit = { onEditRequest(person) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PersonRow(
    person: Person,
    isReorderTarget: Boolean,
    onToggle: () -> Unit,
    onMove: () -> Unit,
    onLongPress: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onEdit: () -> Unit
) {
    val alpha by animateFloatAsState(
        targetValue = if (person.isDelivered) 0.56f else 1f,
        animationSpec = tween(240),
        label = "person_completion_alpha"
    )
    val mainTextColor by animateColorAsState(
        targetValue = if (person.isDelivered) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        animationSpec = tween(240),
        label = "person_completion_color"
    )
    val textDecoration = if (person.isDelivered) TextDecoration.LineThrough else TextDecoration.None

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .animateContentSize()
            .then(
                if (isReorderTarget) {
                    Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .border(2.dp, PrimaryBlue, RoundedCornerShape(12.dp))
                        .background(PrimaryBlue.copy(alpha = 0.08f))
                } else Modifier
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(alpha)
                .pointerInput(person.id) {
                    detectTapGestures(
                        onLongPress = { onLongPress() }
                    )
                }
                .padding(vertical = 6.dp, horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(
                checked = person.isDelivered,
                onCheckedChange = { onToggle() },
                colors = CheckboxDefaults.colors(checkedColor = AccentGreen)
            )
            Column(modifier = Modifier.weight(1f)) {
                val namePart = if (person.name != null) "${person.name} - " else ""
                Text(
                    text = "$namePart${person.address}",
                    style = MaterialTheme.typography.bodyMedium,
                    textDecoration = textDecoration,
                    color = mainTextColor,
                    fontWeight = if (person.isDelivered) FontWeight.Normal else FontWeight.Medium
                )
                Row {
                    Text(
                        "(${person.district ?: "НЕОПР"})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textDecoration = textDecoration
                    )
                    if (person.role != null) {
                        Text(
                            ", ${person.role}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textDecoration = textDecoration
                        )
                    }
                    if (person.timeGroup.isNotBlank()) {
                        Text(
                            " · до ${person.timeGroup}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            textDecoration = textDecoration
                        )
                    }
                }
            }
            IconButton(onClick = onMove, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Rounded.SwapHoriz,
                    contentDescription = "Переместить",
                    tint = PrimaryBlue,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        AnimatedVisibility(visible = isReorderTarget) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Порядок:",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = onMoveUp,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Выше", modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Выше")
                    }
                    FilledTonalButton(
                        onClick = onMoveDown,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Ниже", modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Ниже")
                    }
                }
                Spacer(Modifier.height(6.dp))
                FilledTonalButton(
                    onClick = onEdit,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Rounded.Edit, contentDescription = "Редактировать", modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Редактировать")
                }
            }
        }
    }
}

@Composable
private fun MoveBottomSheetContent(
    person: Person,
    timeSlots: List<String>,
    onMoveToTimeSlot: (String) -> Unit,
    onMoveToDriver: (Driver) -> Unit,
    onMoveToDistrict: (String) -> Unit,
    onClose: () -> Unit
) {
    val districts = listOf(
        "СЗР", "ЮЗР", "БОГДАНКА", "ЦЕНТР", "НОВЫЙ", "НЧК", "НЮР", "КУГЕСИ"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 32.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Переместить",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, contentDescription = "Закрыть")
            }
        }

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    "${person.name ?: ""} ${person.address}".trim(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    listOfNotNull(
                        person.district ?: "НЕОПР",
                        person.role,
                        person.timeGroup.takeIf { it.isNotBlank() }?.let { "до $it" }
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(Modifier.height(20.dp))

        SectionHeader(icon = { Icon(Icons.Rounded.Schedule, null, tint = PrimaryBlue, modifier = Modifier.size(20.dp)) }, title = "Слот (вышел раньше)")
        Spacer(Modifier.height(10.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            timeSlots.forEach { slot ->
                val selected = slot == person.timeGroup
                FilterChip(
                    selected = selected,
                    onClick = { if (!selected) onMoveToTimeSlot(slot) },
                    label = {
                        Text(
                            "до $slot",
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center
                        )
                    },
                    modifier = Modifier.weight(1f),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = PrimaryBlue,
                        selectedLabelColor = Color.White
                    )
                )
            }
        }

        Spacer(Modifier.height(20.dp))

        SectionHeader(icon = { Icon(Icons.Rounded.DirectionsCar, null, tint = PrimaryBlue, modifier = Modifier.size(20.dp)) }, title = "Водитель")
        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Driver.entries.forEach { drv ->
                Surface(
                    onClick = { onMoveToDriver(drv) },
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(PrimaryBlue.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "${drv.number}",
                                fontWeight = FontWeight.Bold,
                                color = PrimaryBlue
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(drv.title, fontWeight = FontWeight.SemiBold)
                            Text(
                                drv.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(20.dp))

        SectionHeader(icon = { Icon(Icons.Rounded.Place, null, tint = PrimaryBlue, modifier = Modifier.size(20.dp)) }, title = "Район")
        Spacer(Modifier.height(10.dp))
        districts.chunked(4).forEach { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            ) {
                row.forEach { d ->
                    val selected = d == person.district
                    FilterChip(
                        selected = selected,
                        onClick = { if (!selected) onMoveToDistrict(d) },
                        label = {
                            Text(
                                text = d,
                                fontSize = 10.sp,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Center
                            )
                        },
                        modifier = Modifier.weight(1f),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = PrimaryBlue,
                            selectedLabelColor = Color.White
                        )
                    )
                }
                repeat(4 - row.size) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(icon: @Composable () -> Unit, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        icon()
        Spacer(Modifier.width(8.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}


private val editableRoleOptions = listOf(
    "офф" to "Офф",
    "офф-ран" to "Ран",
    "кух" to "Кух",
    "клин" to "Клин",
    "хост" to "Хост",
    "бар" to "Бар",
    "дост" to "Дост",
    "кар" to "Кар",
    "мен" to "Мен"
)

private fun canonicalEditableRole(value: String): String? {
    val key = value.trim().lowercase(java.util.Locale("ru")).replace('ё', 'е').replace(Regex("\\s+"), " ")
    return when (key) {
        "офф", "официант", "официанты", "офики", "офис", "офисы", "офницы", "офники", "вип", "развоз", "терраса" -> "офф"
        "офф-ран", "офф ран", "раннер", "ранеры" -> "офф-ран"
        "кух", "кухня" -> "кух"
        "клин", "клининг" -> "клин"
        "хост", "хостес", "хостушки", "хосты", "милашки" -> "хост"
        "бар", "бармен", "барменчики" -> "бар"
        "дост", "доставка" -> "дост"
        "кар", "караоке", "ка" -> "кар"
        "мен", "менеджер", "менеджеры" -> "мен"
        else -> null
    }
}

@Composable
private fun PersonRoleSelector(role: String, onRoleChange: (String) -> Unit) {
    val canonical = canonicalEditableRole(role)
    val options = buildList {
        addAll(editableRoleOptions)
        if (role.isNotBlank() && canonical == null) add(role to role)
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Роль", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        options.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                row.forEach { (value, label) ->
                    FilterChip(
                        selected = if (value.isBlank()) role.isBlank() else if (canonical != null) canonical == value else role == value,
                        onClick = { onRoleChange(value) },
                        label = {
                            Text(
                                text = label,
                                fontSize = 10.sp,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Center
                            )
                        },
                        modifier = Modifier.weight(1f),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = PrimaryBlue,
                            selectedLabelColor = Color.White
                        )
                    )
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun EditPersonDialog(
    person: Person,
    timeSlots: List<String>,
    onDismiss: () -> Unit,
    onSave: (name: String?, address: String, district: String?, role: String?, timeGroup: String) -> Unit
) {
    var name by remember { mutableStateOf(person.name ?: "") }
    var address by remember { mutableStateOf(person.address) }
    var district by remember { mutableStateOf(person.district ?: "") }
    var role by remember { mutableStateOf(person.role ?: "") }
    var timeGroup by remember { mutableStateOf(person.timeGroup) }

    val districts = listOf(
        "СЗР", "ЮЗР", "БОГДАНКА", "ЦЕНТР", "НОВЫЙ", "НЧК", "НЮР", "КУГЕСИ"
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "Редактировать",
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Имя") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text("Адрес") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                PersonRoleSelector(role = role, onRoleChange = { role = it })
                Text(
                    "Район",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                districts.chunked(4).forEach { row ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        row.forEach { d ->
                            FilterChip(
                                selected = district == d,
                                onClick = { district = d },
                                label = {
                                    Text(
                                        text = d,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.fillMaxWidth(),
                                        textAlign = TextAlign.Center
                                    )
                                },
                                modifier = Modifier.weight(1f),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = PrimaryBlue,
                                    selectedLabelColor = Color.White
                                )
                            )
                        }
                        repeat(4 - row.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
                Text(
                    "Слот",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    timeSlots.forEach { slot ->
                        FilterChip(
                            selected = timeGroup == slot,
                            onClick = { timeGroup = slot },
                            label = {
                                Text(
                                    slot,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.fillMaxWidth(),
                                    textAlign = TextAlign.Center
                                )
                            },
                            modifier = Modifier.weight(1f),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = PrimaryBlue,
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (address.isNotBlank()) {
                        onSave(
                            name.ifBlank { null },
                            address.trim(),
                            district.ifBlank { null },
                            role.ifBlank { null },
                            timeGroup
                        )
                    }
                },
                enabled = address.isNotBlank()
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}


@Composable
private fun AddPersonDialog(
    timeSlots: List<String>,
    defaultTime: String,
    onDismiss: () -> Unit,
    onSave: (name: String?, address: String, district: String?, role: String?, timeGroup: String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var district by remember { mutableStateOf("") }
    var role by remember { mutableStateOf("") }
    var timeGroup by remember { mutableStateOf(defaultTime) }

    val districts = listOf(
        "СЗР", "ЮЗР", "БОГДАНКА", "ЦЕНТР", "НОВЫЙ", "НЧК", "НЮР", "КУГЕСИ"
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "Добавить человека",
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Имя") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text("Адрес") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                PersonRoleSelector(role = role, onRoleChange = { role = it })
                Text(
                    "Район",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                districts.chunked(4).forEach { row ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        row.forEach { d ->
                            FilterChip(
                                selected = district == d,
                                onClick = { district = d },
                                label = {
                                    Text(
                                        text = d,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.fillMaxWidth(),
                                        textAlign = TextAlign.Center
                                    )
                                },
                                modifier = Modifier.weight(1f),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = PrimaryBlue,
                                    selectedLabelColor = Color.White
                                )
                            )
                        }
                        repeat(4 - row.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
                Text(
                    "Слот",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    timeSlots.forEach { slot ->
                        FilterChip(
                            selected = timeGroup == slot,
                            onClick = { timeGroup = slot },
                            label = {
                                Text(
                                    slot,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.fillMaxWidth(),
                                    textAlign = TextAlign.Center
                                )
                            },
                            modifier = Modifier.weight(1f),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = PrimaryBlue,
                                selectedLabelColor = Color.White
                            )
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (address.isNotBlank()) {
                        onSave(
                            name.ifBlank { null },
                            address.trim(),
                            district.ifBlank { null },
                            role.ifBlank { null },
                            timeGroup
                        )
                    }
                },
                enabled = address.isNotBlank()
            ) {
                Text("Добавить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}