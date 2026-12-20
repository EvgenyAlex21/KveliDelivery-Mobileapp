package com.kvelidelivery.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Divider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.delay
import com.kvelidelivery.app.cloud.CloudApi

@Composable
fun EnrollmentDialog(
    initialName: String,
    loading: Boolean,
    error: String?,
    onDismissError: () -> Unit = {},
    onEnroll: (String, String) -> Unit
) {
    var name by androidx.compose.runtime.remember(initialName) { androidx.compose.runtime.mutableStateOf(initialName.take(20)) }
    var code by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
    AlertDialog(
        onDismissRequest = {},
        icon = { androidx.compose.material3.Icon(Icons.Rounded.Shield, null, tint = MaterialTheme.colorScheme.primary) },
        title = {
            Text(
                "Присоединиться к команде",
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Укажите имя и одноразовый код приглашения. Разработчик может войти своим способом.",
                    style = MaterialTheme.typography.bodyMedium
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.length <= 20) name = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Ваше имя") },
                    singleLine = true,
                    enabled = !loading
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Код приглашения") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    enabled = !loading
                )
                TimedMessage(
                    message = error,
                    tone = MessageTone.Error,
                    onDismiss = onDismissError
                )
            }
        },
        confirmButton = {
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Button(
                    onClick = { onEnroll(name.trim(), code.trim()) },
                    enabled = !loading && name.trim().length >= 2 && code.isNotBlank()
                ) {
                    if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("Присоединиться")
                }
            }
        }
    )
}


@Composable
fun DriverDisplayNameDialog(
    initialName: String,
    loading: Boolean,
    error: String?,
    onDismissError: () -> Unit = {},
    onSave: (String) -> Unit
) {
    var name by androidx.compose.runtime.remember(initialName) { androidx.compose.runtime.mutableStateOf(initialName.take(20)) }
    AlertDialog(
        onDismissRequest = {},
        icon = { androidx.compose.material3.Icon(Icons.Rounded.Shield, null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Укажите имя для работы", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Для занятия водительского места вместо логина разработчика нужно указать имя.", style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.length <= 20) name = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Ваше имя") },
                    singleLine = true,
                    enabled = !loading
                )
                TimedMessage(message = error, tone = MessageTone.Error, onDismiss = onDismissError)
            }
        },
        confirmButton = {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Button(
                    onClick = { onSave(name.trim()) },
                    enabled = !loading && name.trim().length in 2..20 && !name.trim().equals("x_evgenyalex_x", true)
                ) {
                    if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Text("Сохранить имя")
                }
            }
        }
    )
}

@Composable
fun DeviceAccessDisabledDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { androidx.compose.material3.Icon(Icons.Rounded.Lock, null, tint = MaterialTheme.colorScheme.error) },
        title = { Text("Доступ временно отключен", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
        text = {
            Text(
                "Разработчик временно приостановил доступ этого устройства. Доступ восстановится автоматически после разрешения.",
                textAlign = TextAlign.Center
            )
        },
        confirmButton = {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                TextButton(onClick = onDismiss) { Text("Понятно") }
            }
        }
    )
}

@Composable
fun DeveloperLoginDialog(
    loading: Boolean,
    error: String?,
    onDismissError: () -> Unit = {},
    onLogin: (String, String) -> Unit,
    onDismiss: () -> Unit
) {
    var login by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
    var password by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f).widthIn(max = 460.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp
        ) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(52.dp)) {
                        androidx.compose.material3.Icon(
                            Icons.Rounded.AdminPanelSettings,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(13.dp)
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Режим разработчика", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text("Защищенный доступ к команде", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(
                    "Войдите, чтобы управлять устройствами, рабочими местами и приглашениями.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = login,
                    onValueChange = { login = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Логин") },
                    singleLine = true,
                    enabled = !loading
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Пароль") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    enabled = !loading
                )
                TimedMessage(
                    message = error,
                    tone = MessageTone.Error,
                    onDismiss = onDismissError
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onDismiss, enabled = !loading) { Text("Отмена") }
                    Button(
                        onClick = { onLogin(login.trim(), password) },
                        enabled = !loading && login.isNotBlank() && password.isNotBlank()
                    ) {
                        if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else {
                            androidx.compose.material3.Icon(Icons.Rounded.Key, null, Modifier.size(18.dp))
                            Spacer(Modifier.size(8.dp))
                            Text("Войти")
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DeveloperPanelDialog(
    overview: CloudApi.AdminOverview?,
    loading: Boolean,
    message: String?,
    messageIsError: Boolean = false,
    onDismissMessage: () -> Unit = {},
    onRefresh: () -> Unit,
    onForceRelease: (Int) -> Unit,
    onDisableDevice: (String) -> Unit,
    onEnableDevice: (String) -> Unit,
    onDeleteDevice: (String, String?) -> Unit,
    currentDeviceId: String,
    onResetAll: () -> Unit,
    onClearBoard: () -> Unit,
    onClearEmployees: () -> Unit,
    onClearStatistics: () -> Unit,
    onCreateInvite: () -> Unit,
    inviteCode: String? = null,
    onLogout: () -> Unit,
    onDismiss: () -> Unit,
    refreshing: Boolean = false,
    onAutoRefresh: (() -> Unit)? = null,
    invisibleEnabled: Boolean = false,
    onInvisibleChange: (Boolean) -> Unit = {}
) {
    var showResetConfirmation by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var showClearBoardConfirmation by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var showClearEmployeesConfirmation by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var showClearStatisticsConfirmation by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var forceReleaseDriver by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Int?>(null) }
    var deletingDeveloperDevice by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<CloudApi.AdminDevice?>(null) }
    var developerDeletePassword by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
    var showSelfDisableWarning by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    var codeCopied by androidx.compose.runtime.remember(inviteCode) { androidx.compose.runtime.mutableStateOf(false) }
    val clipboardManager = LocalClipboardManager.current
    val occupiedCount = overview?.slots?.count { it.occupied } ?: 0
    val deviceCount = overview?.devices?.size ?: 0

    LaunchedEffect(Unit) {
        while (true) {
            delay(5_000)
            (onAutoRefresh ?: onRefresh).invoke()
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.94f).widthIn(max = 620.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 12.dp
        ) {
            Column(
                Modifier.fillMaxSize().padding(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(13.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(48.dp)
                    ) {
                        androidx.compose.material3.Icon(
                            Icons.Rounded.AdminPanelSettings,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Панель разработчика", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text("Управление группой и устройствами", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    androidx.compose.material3.IconButton(onClick = onRefresh, enabled = !loading && !refreshing) {
                        if (refreshing) {
                            CircularProgressIndicator(Modifier.size(21.dp), strokeWidth = 2.dp)
                        } else {
                            androidx.compose.material3.Icon(Icons.Rounded.Refresh, contentDescription = "Обновить данные")
                        }
                    }
                    androidx.compose.material3.IconButton(onClick = onDismiss) {
                        androidx.compose.material3.Icon(Icons.Rounded.Close, contentDescription = "Закрыть")
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.48f),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.Icon(Icons.Rounded.CloudDone, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(19.dp))
                            Text("Автообновление каждые 5 секунд", modifier = Modifier.padding(start = 9.dp).weight(1f), style = MaterialTheme.typography.bodySmall)
                            Text(if (refreshing) "Обновляем" else "Актуально", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (refreshing || loading) {
                            androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }

                if (overview?.sharedBoardEnabled == true) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    "Инвиз разработчика",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "Позволяет открыть список любого водителя, не занимая его рабочее место",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    if (invisibleEnabled) "Включен · действия от разработчика"
                                    else "Выключен · обычный режим",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (invisibleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = invisibleEnabled,
                                onCheckedChange = onInvisibleChange,
                                enabled = !loading
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(15.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Рабочие места", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant) {
                                Text("$occupiedCount / 3 занято", modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        val slots = overview?.slots.orEmpty().sortedBy { it.number }
                        if (slots.isEmpty()) {
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f)), shape = RoundedCornerShape(17.dp)) {
                                Text("Нет данных. Нажмите обновить.", modifier = Modifier.padding(14.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            slots.forEach { slot ->
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)),
                                    shape = RoundedCornerShape(17.dp)
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(11.dp)
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(12.dp),
                                            color = if (slot.occupied) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                                            modifier = Modifier.size(42.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text("${slot.number}", fontWeight = FontWeight.Bold, color = if (slot.occupied) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer)
                                            }
                                        }
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text("Водитель №${slot.number}", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                            Text(
                                                if (slot.occupied) slot.displayName ?: "Занято · устройство подключено" else "Свободно",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (slot.occupied) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            if (slot.occupied && !slot.leaseUntil.isNullOrBlank()) {
                                                Text("Аренда до ${formatDeveloperTimestamp(slot.leaseUntil)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                        Surface(
                                            shape = CircleShape,
                                            color = if (slot.occupied) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
                                        ) {
                                            Text(
                                                if (slot.occupied) "Занято" else "Свободно",
                                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (slot.occupied) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
                                            )
                                        }
                                        if (slot.occupied) {
                                            TextButton(onClick = { forceReleaseDriver = slot.number }, enabled = !loading) { Text("Завершить") }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))

                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.Icon(Icons.Rounded.Devices, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Text("Устройства", modifier = Modifier.padding(start = 9.dp).weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant) {
                                Text("$deviceCount", modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        if (overview?.devices.isNullOrEmpty()) {
                            Text("Подключенных устройств пока нет.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            overview?.devices?.forEach { device ->
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)),
                                    shape = RoundedCornerShape(17.dp)
                                ) {
                                    Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                Text(device.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                                Text(device.model.ifBlank { "Модель не определена" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            Surface(
                                                color = if (device.active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer,
                                                shape = CircleShape
                                            ) {
                                                Text(
                                                    if (device.active) "Доступ разрешен" else "Доступ отключен",
                                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (device.active) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onErrorContainer
                                                )
                                            }
                                        }
                                        Text("Последняя активность · ${formatDeveloperTimestamp(device.lastSeen)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        val protectedDeveloperDevice = device.isDeveloper || device.isCurrentDeveloper || device.id == currentDeviceId
                                        val currentDeveloperDevice = device.isCurrentDeveloper || device.id == currentDeviceId
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                                            TextButton(
                                                onClick = {
                                                    if (device.active && currentDeveloperDevice) {
                                                        showSelfDisableWarning = true
                                                    } else if (device.active) {
                                                        onDisableDevice(device.id)
                                                    } else {
                                                        onEnableDevice(device.id)
                                                    }
                                                },
                                                enabled = !loading
                                            ) {
                                                Text(if (device.active) "Отключить" else "Включить")
                                            }
                                            TextButton(
                                                onClick = {
                                                    if (protectedDeveloperDevice) {
                                                        developerDeletePassword = ""
                                                        deletingDeveloperDevice = device
                                                    } else {
                                                        onDeleteDevice(device.id, null)
                                                    }
                                                },
                                                enabled = !loading
                                            ) {
                                                Text("Удалить", color = MaterialTheme.colorScheme.error)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))

                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.Icon(Icons.Rounded.History, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Text("Последние действия", modifier = Modifier.padding(start = 9.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        }
                        if (overview?.audit.isNullOrEmpty()) {
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f)), shape = RoundedCornerShape(16.dp)) {
                                Text("История пока пуста.", modifier = Modifier.padding(13.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f)), shape = RoundedCornerShape(17.dp)) {
                                Column(Modifier.padding(horizontal = 13.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                                    overview?.audit?.take(6)?.forEachIndexed { index, event ->
                                        Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(29.dp)) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    androidx.compose.material3.Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(16.dp))
                                                }
                                            }
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text(developerActionLabel(event.action) + (event.target?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                                                Text(formatDeveloperTimestamp(event.createdAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                        if (index < (overview?.audit?.take(6)?.lastIndex ?: 0)) Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.28f))
                                    }
                                }
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Text("Управление", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        TimedMessage(
                            message = message,
                            tone = if (messageIsError) MessageTone.Error else MessageTone.Success,
                            onDismiss = onDismissMessage
                        )
                        Button(onClick = onCreateInvite, enabled = !loading, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(15.dp)) {
                            if (loading) CircularProgressIndicator(Modifier.size(17.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                            else androidx.compose.material3.Icon(Icons.Rounded.Key, null, Modifier.size(18.dp))
                            Spacer(Modifier.size(8.dp))
                            Text("Создать код приглашения")
                        }
                        if (!inviteCode.isNullOrBlank()) {
                            Surface(color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f), shape = RoundedCornerShape(15.dp)) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("Код приглашения", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                        Text(inviteCode, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                    }
                                    TextButton(onClick = {
                                        clipboardManager.setText(AnnotatedString(inviteCode))
                                        codeCopied = true
                                    }) { Text("Копировать") }
                                }
                            }
                        }
                        TimedMessage(
                            message = if (codeCopied) "Код приглашения скопирован." else null,
                            tone = MessageTone.Success,
                            onDismiss = { codeCopied = false }
                        )
                        OutlinedButton(
                            onClick = { showClearBoardConfirmation = true },
                            enabled = !loading && (overview?.sharedBoardEnabled != false),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(15.dp)
                        ) {
                            androidx.compose.material3.Icon(Icons.Rounded.Delete, null, Modifier.size(18.dp))
                            Spacer(Modifier.size(8.dp))
                            Text("Очистить общий список текущего дня")
                        }
                        OutlinedButton(
                            onClick = { showClearEmployeesConfirmation = true },
                            enabled = !loading,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(15.dp)
                        ) {
                            androidx.compose.material3.Icon(Icons.Rounded.Delete, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                            Spacer(Modifier.size(8.dp))
                            Text("Очистить базу сотрудников", color = MaterialTheme.colorScheme.error)
                        }
                        OutlinedButton(
                            onClick = { showClearStatisticsConfirmation = true },
                            enabled = !loading,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(15.dp)
                        ) {
                            androidx.compose.material3.Icon(Icons.Rounded.Delete, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                            Spacer(Modifier.size(8.dp))
                            Text("Очистить общую статистику", color = MaterialTheme.colorScheme.error)
                        }
                        OutlinedButton(
                            onClick = { showResetConfirmation = true },
                            enabled = !loading,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(15.dp)
                        ) {
                            androidx.compose.material3.Icon(Icons.Rounded.WarningAmber, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                            Spacer(Modifier.size(8.dp))
                            Text("Завершить все водительские сессии", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }

                Divider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onDismiss) { Text("Закрыть") }
                    TextButton(onClick = onLogout, enabled = !loading) {
                        androidx.compose.material3.Icon(Icons.Rounded.Logout, null, Modifier.size(17.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("Выйти из режима")
                    }
                }
            }
        }
    }

    if (showSelfDisableWarning) {
        AlertDialog(
            onDismissRequest = { showSelfDisableWarning = false },
            icon = { androidx.compose.material3.Icon(Icons.Rounded.AdminPanelSettings, null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("Нельзя отключить себя", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
            text = { Text("На этом устройстве открыт режим разработчика. Сначала выйдите из режима или войдите в него с другого устройства, чтобы изменить доступ этого устройства.") },
            confirmButton = {
                TextButton(onClick = { showSelfDisableWarning = false }) {
                    Text("Понятно")
                }
            }
        )
    }

    deletingDeveloperDevice?.let { device ->
        AlertDialog(
            onDismissRequest = {
                deletingDeveloperDevice = null
                developerDeletePassword = ""
            },
            icon = { androidx.compose.material3.Icon(Icons.Rounded.AdminPanelSettings, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Удаление устройства разработчика", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Это устройство использовало режим разработчика. Для подтверждения удаления введите пароль разработчика. Регистрация устройства и его водительские сессии будут удалены; для повторного подключения потребуется новый код.")
                    OutlinedTextField(
                        value = developerDeletePassword,
                        onValueChange = { developerDeletePassword = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Пароль разработчика") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val password = developerDeletePassword
                        deletingDeveloperDevice = null
                        developerDeletePassword = ""
                        onDeleteDevice(device.id, password)
                    },
                    enabled = !loading && developerDeletePassword.isNotBlank()
                ) {
                    Text("Подтвердить удаление", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    deletingDeveloperDevice = null
                    developerDeletePassword = ""
                }) { Text("Отмена") }
            }
        )
    }

    forceReleaseDriver?.let { number ->
        AlertDialog(
            onDismissRequest = { forceReleaseDriver = null },
            icon = { androidx.compose.material3.Icon(Icons.Rounded.WarningAmber, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Завершить сессию водителя №$number?") },
            text = { Text("Рабочее место освободится. Общий список сохранится.") },
            confirmButton = {
                TextButton(onClick = { forceReleaseDriver = null; onForceRelease(number) }, enabled = !loading) {
                    Text("Завершить сессию", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { forceReleaseDriver = null }) { Text("Отмена") } }
        )
    }
    if (showClearBoardConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearBoardConfirmation = false },
            icon = { androidx.compose.material3.Icon(Icons.Rounded.WarningAmber, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Очистить общий список?") },
            text = { Text("Будет удален список за текущий рабочий день на всех устройствах. Рабочие места и регистрации устройств останутся.") },
            confirmButton = {
                TextButton(onClick = { showClearBoardConfirmation = false; onClearBoard() }, enabled = !loading) {
                    Text("Очистить список", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { showClearBoardConfirmation = false }) { Text("Отмена") } }
        )
    }
    if (showClearEmployeesConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearEmployeesConfirmation = false },
            icon = { androidx.compose.material3.Icon(Icons.Rounded.WarningAmber, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Очистить базу сотрудников?") },
            text = { Text("Общая база сотрудников будет удалена на сервере. На устройствах записи исчезнут после ближайшей синхронизации. Списки текущего развоза и водительские места не изменятся.") },
            confirmButton = {
                TextButton(onClick = { showClearEmployeesConfirmation = false; onClearEmployees() }, enabled = !loading) {
                    Text("Очистить базу", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { showClearEmployeesConfirmation = false }) { Text("Отмена") } }
        )
    }
    if (showClearStatisticsConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearStatisticsConfirmation = false },
            icon = { androidx.compose.material3.Icon(Icons.Rounded.WarningAmber, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Очистить общую статистику?") },
            text = { Text("Общая статистика будет удалена на сервере и на устройствах после синхронизации. Локальная статистика устройств останется.") },
            confirmButton = {
                TextButton(onClick = { showClearStatisticsConfirmation = false; onClearStatistics() }, enabled = !loading) {
                    Text("Очистить статистику", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { showClearStatisticsConfirmation = false }) { Text("Отмена") } }
        )
    }
    if (showResetConfirmation) {
        AlertDialog(
            onDismissRequest = { showResetConfirmation = false },
            icon = { androidx.compose.material3.Icon(Icons.Rounded.WarningAmber, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Завершить все сессии?") },
            text = { Text("Все водительские места освободятся. Общий список текущего рабочего дня останется сохраненным.") },
            confirmButton = {
                TextButton(onClick = { showResetConfirmation = false; onResetAll() }, enabled = !loading) {
                    Text("Завершить все", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { showResetConfirmation = false }) { Text("Отмена") } }
        )
    }
}

private fun formatDeveloperTimestamp(value: String?): String {
    if (value.isNullOrBlank()) return "не подключалось"
    return runCatching {
        java.time.Instant.parse(value)
            .atZone(java.time.ZoneId.of("Europe/Moscow"))
            .format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm"))
    }.getOrDefault(value)
}

private fun developerActionLabel(action: String): String = when (action) {
    "developer_login" -> "Вход разработчика"
    "force_release_driver" -> "Завершена сессия водителя"
    "disable_device" -> "Устройство отключено"
    "enable_device" -> "Устройство допущено"
    "delete_device" -> "Устройство удалено"
    "create_enrollment_code" -> "Создан код приглашения"
    "reset_all_sessions" -> "Сброшены все водительские сессии"
    "clear_delivery_board" -> "Общий список очищен"
    else -> action
}
