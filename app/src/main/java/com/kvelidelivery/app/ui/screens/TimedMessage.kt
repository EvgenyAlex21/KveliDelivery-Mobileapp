package com.kvelidelivery.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

enum class MessageTone {
    Error,
    Success,
    Info,
    Warning
}

@Composable
fun TimedMessage(
    message: String?,
    tone: MessageTone = MessageTone.Info,
    modifier: Modifier = Modifier,
    autoDismiss: Boolean = true,
    onDismiss: () -> Unit = {}
) {
    var visible by remember { mutableStateOf(false) }

    LaunchedEffect(message) {
        if (message.isNullOrBlank()) {
            visible = false
        } else {
            visible = true
            if (autoDismiss) {
                delay(5_260L)
                visible = false
                onDismiss()
            }
        }
    }

    val shape = RoundedCornerShape(16.dp)
    val accent = when (tone) {
        MessageTone.Error -> MaterialTheme.colorScheme.error
        MessageTone.Success -> MaterialTheme.colorScheme.secondary
        MessageTone.Info -> MaterialTheme.colorScheme.primary
        MessageTone.Warning -> MaterialTheme.colorScheme.tertiary
    }
    val container = when (tone) {
        MessageTone.Error -> MaterialTheme.colorScheme.errorContainer
        MessageTone.Success -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f)
        MessageTone.Info -> MaterialTheme.colorScheme.primaryContainer
        MessageTone.Warning -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.18f)
    }
    val content = when (tone) {
        MessageTone.Error -> MaterialTheme.colorScheme.onErrorContainer
        MessageTone.Success, MessageTone.Warning -> MaterialTheme.colorScheme.onSurface
        MessageTone.Info -> MaterialTheme.colorScheme.onPrimaryContainer
    }

    AnimatedVisibility(
        visible = visible && !message.isNullOrBlank(),
        modifier = modifier,
        enter = fadeIn(tween(220, easing = FastOutSlowInEasing)) +
            slideInVertically(tween(260, easing = FastOutSlowInEasing)) { -it / 5 } +
            expandVertically(tween(260, easing = FastOutSlowInEasing)),
        exit = fadeOut(tween(180, easing = FastOutSlowInEasing)) +
            slideOutVertically(tween(180, easing = FastOutSlowInEasing)) { -it / 6 } +
            shrinkVertically(tween(180, easing = FastOutSlowInEasing))
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, accent.copy(alpha = 0.42f), shape),
            shape = shape,
            color = container,
            tonalElevation = 1.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 13.dp, top = 10.dp, end = 5.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                val icon = when (tone) {
                    MessageTone.Error, MessageTone.Warning -> Icons.Rounded.WarningAmber
                    MessageTone.Success -> Icons.Rounded.CheckCircle
                    MessageTone.Info -> Icons.Rounded.Info
                }
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(21.dp)
                )
                Text(
                    text = message.orEmpty(),
                    modifier = Modifier.weight(1f),
                    color = content,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Justify
                )
                Spacer(Modifier.width(1.dp))
                if (autoDismiss) {
                    IconButton(
                        onClick = {
                            visible = false
                            onDismiss()
                        },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Закрыть сообщение",
                            tint = content,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }
        }
    }
}

fun messageToneForText(message: String?): MessageTone {
    val value = message.orEmpty().trim().lowercase()
    return when {
        value.startsWith("ошибка") ||
            value.startsWith("не удалось") ||
            value.startsWith("не получилось") ||
            value.contains("некоррект") ||
            value.contains("неверн") ||
            value.contains("запрещ") ||
            value.contains("потеряна") ||
            value.contains("истек") ||
            value.contains("не найден") ||
            value.startsWith("файл не похож") ||
            value.startsWith("в файле нет") ||
            value.startsWith("таблица пуста") ||
            value.startsWith("таблица не соответствует") ||
            value.startsWith("не найден столбец") ||
            value.startsWith("не найдено ни одной") ||
            value.contains("доступен только") ||
            value.contains("завершил аренду") ||
            value.contains("отключено от группы") -> MessageTone.Error
        value.startsWith("сохранено") ||
            value.startsWith("сохранен") ||
            value.startsWith("экспортировано") ||
            value.startsWith("импортировано") ||
            value.contains("автоматически закрыта") ||
            value.contains("операция выполнена") ||
            value.contains("скопировано") -> MessageTone.Success
        value.startsWith("база сотрудников пуста") ||
            value.contains("внимание") || value.contains("проверьте") -> MessageTone.Warning
        else -> MessageTone.Info
    }
}
