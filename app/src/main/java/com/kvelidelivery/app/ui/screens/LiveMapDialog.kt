package com.kvelidelivery.app.ui.screens

import android.location.Location

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kvelidelivery.app.cloud.CloudApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Properties
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private const val OSM_TILE_SIZE = 256
private const val RESTAURANT_LAT = 56.150997
private const val RESTAURANT_LON = 47.249829

private data class MapTileKey(val zoom: Int, val x: Int, val y: Int) {
    val cacheKey: String get() = "$zoom/$x/$y"
}

private data class MapTilePlacement(val key: MapTileKey, val left: Float, val top: Float)
private data class MapPoint(val x: Double, val y: Double)

private fun projectMapPoint(latitude: Double, longitude: Double, zoom: Int, tileSizePx: Double): MapPoint {
    val scale = tileSizePx * 2.0.pow(zoom)
    val safeLat = latitude.coerceIn(-85.05112878, 85.05112878)
    val sinLat = sin(safeLat * PI / 180.0)
    val x = (longitude + 180.0) / 360.0 * scale
    val y = (0.5 - ln((1.0 + sinLat) / (1.0 - sinLat)) / (4.0 * PI)) * scale
    return MapPoint(x, y)
}

private fun fitMapToPoints(
    locations: List<CloudApi.DriverLocation>,
    width: Float,
    height: Float,
    tileSizePx: Double
): Triple<Int, Double, Double> {
    val coords = buildList {
        add(RESTAURANT_LAT to RESTAURANT_LON)
        locations.forEach { add(it.latitude to it.longitude) }
    }
    if (width <= 0f || height <= 0f || coords.size <= 1) {
        val p = projectMapPoint(RESTAURANT_LAT, RESTAURANT_LON, 13, tileSizePx)
        return Triple(13, p.x, p.y)
    }

    for (zoom in 18 downTo 4) {
        val projected = coords.map { projectMapPoint(it.first, it.second, zoom, tileSizePx) }
        val minX = projected.minOf { it.x }
        val maxX = projected.maxOf { it.x }
        val minY = projected.minOf { it.y }
        val maxY = projected.maxOf { it.y }
        if (maxX - minX <= width - 72f && maxY - minY <= height - 110f) {
            return Triple(zoom, (minX + maxX) / 2.0, (minY + maxY) / 2.0)
        }
    }
    val zoom = 4
    val projected = coords.map { projectMapPoint(it.first, it.second, zoom, tileSizePx) }
    return Triple(zoom, projected.map { it.x }.average(), projected.map { it.y }.average())
}

private suspend fun loadOSMTile(context: Context, key: MapTileKey): Bitmap? = withContext(Dispatchers.IO) {
    val directory = File(context.filesDir, "osm-map-tiles").apply { mkdirs() }
    val imageFile = File(directory, "${key.zoom}-${key.x}-${key.y}.png")
    val metadataFile = File(directory, "${key.zoom}-${key.x}-${key.y}.properties")
    val metadata = Properties()
    if (metadataFile.isFile) runCatching { metadataFile.inputStream().use { stream -> metadata.load(stream) } }

    val now = System.currentTimeMillis()
    val existingBitmap = if (imageFile.isFile) BitmapFactory.decodeFile(imageFile.absolutePath) else null
    val expiresAt = metadata.getProperty("expiresAt")?.toLongOrNull()
        ?: (imageFile.lastModified() + 7L * 24 * 60 * 60 * 1000)
    if (existingBitmap != null && now < expiresAt) {
        return@withContext existingBitmap
    }

    val url = URL("https://tile.openstreetmap.org/${key.zoom}/${key.x}/${key.y}.png")
    var connection: HttpURLConnection? = null
    try {
        connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 7_000
            readTimeout = 9_000
            useCaches = true
            setRequestProperty("User-Agent", "KveliDelivery/1.1 (Android application)")
            setRequestProperty("Accept", "image/png")
            metadata.getProperty("etag")?.let { setRequestProperty("If-None-Match", it) }
            metadata.getProperty("lastModified")?.let { setRequestProperty("If-Modified-Since", it) }
        }

        val responseCode = connection.responseCode
        val cacheControl = connection.getHeaderField("Cache-Control").orEmpty()
        val maxAgeSeconds = Regex("""max-age\s*=\s*(\d+)""", RegexOption.IGNORE_CASE)
            .find(cacheControl)?.groupValues?.getOrNull(1)?.toLongOrNull()
        val expiresHeader = connection.getHeaderFieldDate("Expires", -1L)
        val newExpiry = when {
            maxAgeSeconds != null -> now + maxAgeSeconds * 1000L
            expiresHeader > now -> expiresHeader
            else -> now + 7L * 24 * 60 * 60 * 1000
        }

        if (responseCode == HttpURLConnection.HTTP_NOT_MODIFIED && existingBitmap != null) {
            if (!cacheControl.contains("no-store", ignoreCase = true)) {
                metadata.setProperty("expiresAt", newExpiry.toString())
                metadataFile.outputStream().use { metadata.store(it, "OpenStreetMap tile cache metadata") }
            }
            return@withContext existingBitmap
        }

        if (responseCode != HttpURLConnection.HTTP_OK) return@withContext existingBitmap

        val tempFile = File(directory, imageFile.name + ".tmp")
        connection.inputStream.use { input ->
            FileOutputStream(tempFile).use { output -> input.copyTo(output) }
        }
        val bitmap = BitmapFactory.decodeFile(tempFile.absolutePath)
        if (bitmap != null) {
            if (!cacheControl.contains("no-store", ignoreCase = true)) {
                if (imageFile.exists()) imageFile.delete()
                tempFile.renameTo(imageFile)
                metadata.setProperty("expiresAt", newExpiry.toString())
                connection.getHeaderField("ETag")?.let { metadata.setProperty("etag", it) }
                connection.getHeaderField("Last-Modified")?.let { metadata.setProperty("lastModified", it) }
                metadataFile.outputStream().use { metadata.store(it, "OpenStreetMap tile cache metadata") }
            } else {
                tempFile.delete()
            }
            return@withContext bitmap
        }
        tempFile.delete()
        existingBitmap
    } catch (_: Exception) {
        existingBitmap
    } finally {
        connection?.disconnect()
    }
}

@Composable
fun LiveMapDialog(
    locations: List<CloudApi.DriverLocation>,
    sharingStatus: String,
    myDeviceId: String,
    myLatitude: Double?,
    myLongitude: Double?,
    driverSlots: List<CloudApi.DriverSlot>,
    refreshing: Boolean = false,
    onRefresh: () -> Unit,
    onClose: () -> Unit
) {
    val validLocations = remember(locations) {
        locations.filter {
            it.latitude.isFinite() && it.longitude.isFinite() &&
                it.latitude in -85.05112878..85.05112878 && it.longitude in -180.0..180.0
        }
    }
    var reloadKey by remember { mutableIntStateOf(0) }
    val myLocation = remember(validLocations, myDeviceId) {
        validLocations.firstOrNull { it.deviceId == myDeviceId }
    }
    val slotByNumber = remember(driverSlots) { driverSlots.associateBy { it.number } }
    val origin = remember(myLocation, myLatitude, myLongitude) {
        when {
            myLatitude != null && myLongitude != null -> myLatitude to myLongitude
            myLocation != null -> myLocation.latitude to myLocation.longitude
            else -> null
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.fillMaxWidth().fillMaxHeight(.94f).padding(horizontal = 8.dp),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(Modifier.fillMaxSize().padding(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Карта водителей", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "На карте водителей: ${validLocations.size}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { reloadKey++; onRefresh() }, enabled = !refreshing) {
                        if (refreshing) {
                            CircularProgressIndicator(Modifier.size(21.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Обновить карту")
                        }
                    }
                    IconButton(onClick = onClose) {
                        Icon(Icons.Rounded.Close, contentDescription = "Закрыть")
                    }
                }
                Text(
                    "Квели · ул. Михаила Сеспеля, 11",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val sharingStatusIsError = sharingStatus.contains("не удалось", ignoreCase = true) ||
                    sharingStatus.contains("разрешите", ignoreCase = true) ||
                    sharingStatus.contains("недоступ", ignoreCase = true) ||
                    sharingStatus.contains("нет связи", ignoreCase = true)
                if (!sharingStatusIsError) {
                    Text(
                        sharingStatus,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TimedMessage(
                    message = if (sharingStatusIsError) sharingStatus else null,
                    tone = MessageTone.Error
                )
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    (1..3).forEach { driverNumber ->
                        val location = validLocations.firstOrNull { it.driverNumber == driverNumber }
                        val slot = slotByNumber[driverNumber]
                        val isOccupiedDriver = slot?.occupied == true
                        val isMyOwnLocation = location?.deviceId == myDeviceId
                        val fromMe = if (isOccupiedDriver && location != null && !isMyOwnLocation && origin != null) {
                            distanceMeters(origin.first, origin.second, location.latitude, location.longitude)
                        } else null
                        val toRestaurant = if (isOccupiedDriver && location != null) {
                            distanceMeters(location.latitude, location.longitude, RESTAURANT_LAT, RESTAURANT_LON)
                        } else null
                        val driverName = if (slot?.occupied == true) {
                            slot.displayName?.takeIf { it.isNotBlank() }
                        } else null
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.62f)
                            )
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        "Водитель №$driverNumber${driverName?.let { " · $it" } ?: ""}",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                    Text(
                                        when {
                                            location == null && slot?.occupied == true -> "Ожидаем GPS · проверьте разрешение на устройстве"
                                            location == null -> "Нет активного местоположения"
                                            location.accuracyM != null && location.accuracyM > 100.0 -> "Местоположение получено · точность ${location.accuracyM.toInt()} м"
                                            else -> "Местоположение обновлено · ${location.recordedAt.take(16).replace('T', ' ')}"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        when {
                                            !isOccupiedDriver -> "Рабочее место свободно"
                                            isMyOwnLocation -> "Это вы"
                                            fromMe != null -> "${formatDistance(fromMe)} от вас"
                                            else -> "Расстояние от вас · —"
                                        },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (fromMe != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                    if (toRestaurant != null) {
                                        Text(
                                            "${formatDistance(toRestaurant)} до Квели",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Text(
                    "Расстояния указаны по прямой, не по автомобильному маршруту.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                NativeOSMMap(
                    locations = validLocations,
                    reloadKey = reloadKey,
                    modifier = Modifier.fillMaxWidth().weight(1f)
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "© OpenStreetMap contributors",
                    modifier = Modifier.align(Alignment.End),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun distanceMeters(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Float {
    val result = FloatArray(1)
    Location.distanceBetween(fromLat, fromLon, toLat, toLon, result)
    return result[0]
}

private fun formatDistance(meters: Float): String = when {
    !meters.isFinite() -> "—"
    meters < 1_000f -> "${meters.toInt()} м"
    else -> String.format(java.util.Locale("ru"), "%.1f км", meters / 1_000f)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NativeOSMMap(
    locations: List<CloudApi.DriverLocation>,
    reloadKey: Int,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val context = LocalContext.current
    val tileSizePx = with(density) { OSM_TILE_SIZE.dp.toPx().toDouble() }
    var zoom by remember { mutableIntStateOf(13) }
    var centerX by remember { mutableStateOf(0.0) }
    var centerY by remember { mutableStateOf(0.0) }
    var initialized by remember { mutableStateOf(false) }
    var hasFittedDrivers by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var tileLoadFailed by remember { mutableStateOf(false) }
    val tileImages = remember { mutableStateMapOf<String, androidx.compose.ui.graphics.ImageBitmap>() }

    BoxWithConstraints(modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xFFE6EDF4))) {
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }

        LaunchedEffect(widthPx, heightPx) {
            if (!initialized && widthPx > 0f && heightPx > 0f) {
                val p = projectMapPoint(RESTAURANT_LAT, RESTAURANT_LON, zoom, tileSizePx)
                centerX = p.x
                centerY = p.y
                initialized = true
            }
        }

        LaunchedEffect(locations, widthPx, heightPx, initialized) {
            if (initialized && !hasFittedDrivers && locations.isNotEmpty() && widthPx > 0f && heightPx > 0f) {
                val fit = fitMapToPoints(locations, widthPx, heightPx, tileSizePx)
                zoom = fit.first
                centerX = fit.second
                centerY = fit.third
                hasFittedDrivers = true
            }
        }

        val tilePlan = remember(zoom, centerX, centerY, widthPx, heightPx) {
            buildList {
                if (widthPx > 0f && heightPx > 0f) {
                    val left = centerX - widthPx / 2.0
                    val top = centerY - heightPx / 2.0
                    val minTileX = floor(left / tileSizePx).toInt()
                    val maxTileX = floor((left + widthPx) / tileSizePx).toInt()
                    val minTileY = floor(top / tileSizePx).toInt()
                    val maxTileY = floor((top + heightPx) / tileSizePx).toInt()
                    val tileCount = 2.0.pow(zoom).toInt()
                    for (tileY in minTileY..maxTileY) {
                        if (tileY !in 0 until tileCount) continue
                        for (tileX in minTileX..maxTileX) {
                            val wrappedX = ((tileX % tileCount) + tileCount) % tileCount
                            val leftPx = (tileX * tileSizePx - left).toFloat()
                            val topPx = (tileY * tileSizePx - top).toFloat()
                            add(MapTilePlacement(MapTileKey(zoom, wrappedX, tileY), leftPx, topPx))
                        }
                    }
                }
            }
        }
        val requestedKeys = remember(tilePlan) { tilePlan.map { it.key }.distinct() }

        LaunchedEffect(requestedKeys, reloadKey) {
            if (requestedKeys.isEmpty()) return@LaunchedEffect
            loading = true
            tileLoadFailed = false
            val semaphore = Semaphore(permits = 4)
            val wantedKeys = requestedKeys.map { it.cacheKey }.toSet()
            tileImages.keys.filter { it !in wantedKeys }.forEach { tileImages.remove(it) }
            val results = coroutineScope {
                requestedKeys.map { key ->
                    async {
                        semaphore.withPermit {
                            val bitmap = loadOSMTile(context, key)
                            key.cacheKey to bitmap?.asImageBitmap()
                        }
                    }
                }.awaitAll()
            }
            var loaded = 0
            results.forEach { (key, image) ->
                if (image != null) {
                    tileImages[key] = image
                    loaded++
                }
            }
            loading = false
            tileLoadFailed = loaded == 0
        }

        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectTransformGestures { centroid, pan, zoomChange, _ ->
                    val oldZoom = zoom
                    val desiredZoom = (oldZoom + (kotlin.math.ln(zoomChange.coerceAtLeast(0.1f).toDouble()) / kotlin.math.ln(2.0)).roundToInt()).coerceIn(4, 19)
                    val scale = 2.0.pow(desiredZoom - oldZoom)
                    val anchorX = centerX + (centroid.x - widthPx / 2.0)
                    val anchorY = centerY + (centroid.y - heightPx / 2.0)
                    centerX = anchorX * scale - (centroid.x - widthPx / 2.0) - pan.x
                    centerY = anchorY * scale - (centroid.y - heightPx / 2.0) - pan.y
                    zoom = desiredZoom
                }
            }
        ) {
            drawRect(Color(0xFFE6EDF4))
            tilePlan.forEach { placement ->
                val image = tileImages[placement.key.cacheKey]
                if (image != null) {
                    drawImage(
                        image = image,
                        dstOffset = IntOffset(placement.left.roundToInt(), placement.top.roundToInt()),
                        dstSize = IntSize(tileSizePx.roundToInt(), tileSizePx.roundToInt())
                    )
                }
            }

            val markerRadius = with(density) { 19.dp.toPx() }
            val driverDotRadius = with(density) { 16.dp.toPx() }
            val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                textSize = with(density) { 14.sp.toPx() }
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val restaurantPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.rgb(183, 129, 20)
                textSize = with(density) { 13.sp.toPx() }
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }

            fun markerPosition(latitude: Double, longitude: Double): Offset {
                val point = projectMapPoint(latitude, longitude, zoom, tileSizePx)
                return Offset(
                    (point.x - centerX + widthPx / 2.0).toFloat(),
                    (point.y - centerY + heightPx / 2.0).toFloat()
                )
            }

            val restaurantPoint = markerPosition(RESTAURANT_LAT, RESTAURANT_LON)
            if (restaurantPoint.x in -40f..(size.width + 40f) && restaurantPoint.y in -40f..(size.height + 40f)) {
                drawCircle(Color.White, radius = markerRadius, center = restaurantPoint)
                drawCircle(Color(0xFFFFC857), radius = driverDotRadius, center = restaurantPoint)
                drawIntoCanvas { it.nativeCanvas.drawText("R", restaurantPoint.x, restaurantPoint.y + 5f, restaurantPaint) }
            }
            locations.forEach { location ->
                val point = markerPosition(location.latitude, location.longitude)
                if (point.x in -45f..(size.width + 45f) && point.y in -45f..(size.height + 45f)) {
                    drawCircle(Color.White, radius = markerRadius, center = point)
                    drawCircle(Color(0xFF405CF5), radius = driverDotRadius, center = point)
                    drawIntoCanvas { it.nativeCanvas.drawText(location.driverNumber.toString(), point.x, point.y + 5f, numberPaint) }
                }
            }
        }

        if (loading && tileImages.isEmpty()) {
            CircularProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = Color(0xFF405CF5)
            )
        }
        TimedMessage(
            message = if (tileLoadFailed) "Не удалось загрузить карту. Точки водителей доступны. Нажмите обновить." else null,
            tone = MessageTone.Warning,
            modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp)
        )

        Row(
            modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilledTonalButton(
                onClick = {
                    val next = (zoom + 1).coerceAtMost(19)
                    val factor = 2.0.pow(next - zoom)
                    centerX *= factor
                    centerY *= factor
                    zoom = next
                },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
            ) { Text("+") }
            FilledTonalButton(
                onClick = {
                    val next = (zoom - 1).coerceAtLeast(4)
                    val factor = 2.0.pow(next - zoom)
                    centerX *= factor
                    centerY *= factor
                    zoom = next
                },
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
            ) { Text("−") }
        }
        FilledTonalButton(
            modifier = Modifier.align(Alignment.BottomStart).padding(10.dp),
            onClick = {
                val fit = fitMapToPoints(locations, widthPx, heightPx, tileSizePx)
                zoom = fit.first
                centerX = fit.second
                centerY = fit.third
            },
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp)
        ) { Text("Показать всех") }
    }
}
