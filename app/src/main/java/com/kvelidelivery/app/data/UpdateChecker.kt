package com.kvelidelivery.app.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Проверка обновлений с Google Drive (или любого публичного URL).
 *
 * На Google Диске нужно положить два файла (оба — «доступ по ссылке»):
 *
 * 1) version.json  (текстовый):
 *    {
 *      "versionCode": 2,
 *      "versionName": "1.1",
 *      "apkUrl": "https://drive.google.com/uc?export=download&id=ID_APK_ФАЙЛА",
 *      "packageName": "com.kvelidelivery.app",
 *      "sha256": "64-символьный SHA-256 APK",
 *      "changelog": "Что нового..."
 *    }
 *
 * 2) APK-файл приложения
 *
 * Прямая ссылка на файл Google Drive:
 *   https://drive.google.com/uc?export=download&id=FILE_ID
 * (FILE_ID берется из ссылки «Поделиться»).
 *
 * Локальная БД (EmployeeStore / SessionStore) хранится в SharedPreferences
 * и НЕ стирается при обновлении APK поверх существующего пакета.
 */
class UpdateChecker(private val context: Context) {

    data class UpdateInfo(
        val versionCode: Int,
        val versionName: String,
        val apkUrl: String,
        val changelog: String,
        val packageName: String,
        val sha256: String?
    )

    sealed class CheckResult {
        data class Available(val info: UpdateInfo) : CheckResult()
        object UpToDate : CheckResult()
        data class Error(val message: String) : CheckResult()
    }

    sealed class DownloadResult {
        data class Success(val file: File) : DownloadResult()
        data class Error(val message: String) : DownloadResult()
    }

    sealed class InstallResult {
        object Started : InstallResult()
        object PermissionRequired : InstallResult()
        data class Error(val message: String) : InstallResult()
    }

    /** URL файла version.json на Google Drive. */
    companion object {
        // Пример: https://drive.google.com/uc?export=download&id=ID_ФАЙЛА_version.json
        const val VERSION_JSON_URL =
            "https://drive.google.com/uc?export=download&id=1xByySUGJbWfgZxfDRpNCg2dHKYlLiDBf"

        private const val CONNECT_TIMEOUT = 12_000
        private const val READ_TIMEOUT = 30_000
        private const val MAX_APK_BYTES = 250L * 1024L * 1024L
        private const val MAX_METADATA_BYTES = 1L * 1024L * 1024L
        private const val MAX_REDIRECTS = 8
    }

    fun currentVersionCode(): Int {
        return try {
            val pm = context.packageManager
            val pkg = context.packageName
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0)).longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, 0).versionCode
            }
        } catch (_: Exception) {
            1
        }
    }

    fun currentVersionName(): String {
        return try {
            val pm = context.packageManager
            val pkg = context.packageName
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0)).versionName ?: "?"
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, 0).versionName ?: "?"
            }
        } catch (_: Exception) {
            "?"
        }
    }

    suspend fun checkForUpdate(): CheckResult = withContext(Dispatchers.IO) {
        try {
            if (VERSION_JSON_URL.contains("ЗАМЕНИТЕ")) {
                return@withContext CheckResult.Error(
                    "URL обновлений не настроен. Укажите ID файла version.json в UpdateChecker."
                )
            }
            val body = httpGetString(resolveDriveUrl(VERSION_JSON_URL))
                ?: return@withContext CheckResult.Error("Не удалось загрузить version.json")

            val json = JSONObject(body.trim())
            val remoteCode = json.optInt("versionCode", 0)
            val remoteName = json.optString("versionName", "").trim()
            val apkUrl = json.optString("apkUrl", "").trim()
            val changelog = json.optString("changelog", "")
            val packageName = json.optString("packageName", context.packageName).trim()
                .ifBlank { context.packageName }
            val sha256 = json.optString("sha256", "").trim().lowercase(Locale.ROOT)
                .takeIf { it.isNotBlank() }

            if (remoteCode <= 0 || remoteName.isBlank() || apkUrl.isBlank()) {
                return@withContext CheckResult.Error("Некорректный version.json: нужны versionCode, versionName и apkUrl")
            }
            if (!isHttpsUrl(apkUrl)) {
                return@withContext CheckResult.Error("Ссылка на APK должна использовать HTTPS")
            }
            if (packageName != context.packageName) {
                return@withContext CheckResult.Error("Обновление предназначено для другого приложения ($packageName)")
            }
            if (sha256 != null && !sha256.matches(Regex("^[0-9a-f]{64}$"))) {
                return@withContext CheckResult.Error("В version.json указан некорректный SHA-256 APK")
            }

            val localCode = currentVersionCode()
            if (remoteCode > localCode) {
                CheckResult.Available(
                    UpdateInfo(remoteCode, remoteName, apkUrl, changelog, packageName, sha256)
                )
            } else {
                CheckResult.UpToDate
            }
        } catch (e: Exception) {
            CheckResult.Error(e.message ?: "Ошибка проверки обновлений")
        }
    }

    suspend fun downloadApk(
        info: UpdateInfo,
        onProgress: (Int) -> Unit
    ): DownloadResult = withContext(Dispatchers.IO) {
        try {
            if (!isHttpsUrl(info.apkUrl)) return@withContext DownloadResult.Error("Ссылка на APK должна использовать HTTPS")
            if (info.packageName != context.packageName) {
                return@withContext DownloadResult.Error("Обновление предназначено для другого приложения")
            }
            val fileId = extractDriveFileId(info.apkUrl)
            val candidates = mutableListOf<String>()
            if (fileId != null) {
                // 1) Современный usercontent + confirm=t (обходит virus-scan для публичных файлов)
                candidates += "https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=t"
                // 2) Классический uc + confirm=t
                candidates += "https://drive.google.com/uc?export=download&confirm=t&id=$fileId"
                // 3) Исходный resolve
                candidates += resolveDriveUrl(info.apkUrl)
            } else {
                candidates += resolveDriveUrl(info.apkUrl)
            }

            var lastError = "Не удалось скачать APK"
            for (url in candidates) {
                when (val result = tryDownloadOnce(url, fileId, onProgress)) {
                    is DownloadResult.Success -> {
                        val validationError = validateDownloadedApk(result.file, info)
                        if (validationError == null) return@withContext result
                        result.file.delete()
                        lastError = validationError
                    }
                    is DownloadResult.Error -> lastError = result.message
                }
            }
            DownloadResult.Error(lastError)
        } catch (e: Exception) {
            DownloadResult.Error(e.message ?: "Ошибка скачивания")
        }
    }

    private fun tryDownloadOnce(
        url: String,
        fileId: String?,
        onProgress: (Int) -> Unit
    ): DownloadResult {
        var currentUrl = url
        val cookies = mutableListOf<String>()

        repeat(MAX_REDIRECTS + 1) { hop ->
            if (!isHttpsUrl(currentUrl)) {
                return DownloadResult.Error("Сервер обновлений попытался перейти на небезопасное HTTP-соединение")
            }
            val current = openConnection(currentUrl).apply {
                instanceFollowRedirects = false
                if (cookies.isNotEmpty() && isGoogleDownloadHost(URL(currentUrl).host)) {
                    setRequestProperty("Cookie", cookies.joinToString("; "))
                }
            }

            val code = try {
                current.connect()
                current.responseCode
            } catch (error: Exception) {
                current.disconnect()
                return DownloadResult.Error(error.message ?: "Ошибка соединения с сервером обновлений")
            }

            if (isGoogleDownloadHost(URL(currentUrl).host)) {
                current.headerFields["Set-Cookie"]?.forEach { cookie ->
                    val part = cookie.substringBefore(';')
                    if (part.isNotBlank()) cookies.add(part)
                }
            }

            if (code in 300..399) {
                val location = current.getHeaderField("Location")
                current.disconnect()
                if (location.isNullOrBlank() || hop >= MAX_REDIRECTS) {
                    return DownloadResult.Error("Слишком много перенаправлений при скачивании APK")
                }
                val nextUrl = runCatching { URL(URL(currentUrl), location).toString() }.getOrNull()
                    ?: return DownloadResult.Error("Некорректная ссылка перенаправления")
                if (!isHttpsUrl(nextUrl)) {
                    return DownloadResult.Error("Скачивание APK по HTTP запрещено")
                }
                if (!isGoogleDownloadHost(URL(nextUrl).host)) cookies.clear()
                currentUrl = nextUrl
                return@repeat
            }

            val contentType = (current.contentType ?: "").lowercase(Locale.ROOT)
            val isHtml = contentType.contains("text/html") || contentType.contains("text/plain")
            if (code !in 200..299) {
                val message = runCatching {
                    readAtMost(current.errorStream ?: current.inputStream, 500)
                }.getOrDefault("")
                current.disconnect()
                return DownloadResult.Error("Сервер обновлений вернул HTTP $code${message.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()}")
            }

            if (isHtml) {
                val html = try {
                    current.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val buffer = CharArray(32 * 1024)
                        val output = StringBuilder()
                        while (output.length < 512 * 1024) {
                            val count = reader.read(buffer, 0, minOf(buffer.size, 512 * 1024 - output.length))
                            if (count < 0) break
                            output.append(buffer, 0, count)
                        }
                        output.toString()
                    }
                } catch (_: Exception) {
                    current.errorStream?.let { stream -> runCatching { readAtMost(stream, 512 * 1024) }.getOrDefault("") } ?: ""
                }
                current.disconnect()

                val id = fileId
                    ?: Regex("""name=["']id["']\s+value=["']([0-9A-Za-z_-]+)["']""").find(html)?.groupValues?.get(1)
                    ?: Regex("""[?&]id=([0-9A-Za-z_-]+)""").find(html)?.groupValues?.get(1)
                val confirm = Regex("""name=["']confirm["']\s+value=["']([^"']+)["']""").find(html)?.groupValues?.get(1)
                    ?: Regex("""confirm=([0-9A-Za-z_-]+)""").find(html)?.groupValues?.get(1)
                    ?: "t"
                val uuid = Regex("""name=["']uuid["']\s+value=["']([^"']+)["']""").find(html)?.groupValues?.get(1)
                    ?: Regex("""uuid=([0-9A-Za-z_-]+)""").find(html)?.groupValues?.get(1)

                if (id.isNullOrBlank()) {
                    return DownloadResult.Error("Google Drive вернул страницу подтверждения. Проверьте, что APK доступен «всем по ссылке».")
                }
                val confirmed = buildString {
                    append("https://drive.usercontent.google.com/download?id=$id&export=download&confirm=$confirm")
                    if (!uuid.isNullOrBlank()) append("&uuid=$uuid")
                }
                return downloadBinary(confirmed, cookies, onProgress)
            }
            return downloadFromConnection(current, onProgress)
        }
        return DownloadResult.Error("Не удалось завершить перенаправление при скачивании APK")
    }

    private fun downloadBinary(
        url: String,
        cookies: List<String>,
        onProgress: (Int) -> Unit
    ): DownloadResult {
        var currentUrl = url
        val forwardedCookies = cookies.toMutableList()
        repeat(MAX_REDIRECTS + 1) { hop ->
            if (!isHttpsUrl(currentUrl)) {
                return DownloadResult.Error("Сервер обновлений попытался перейти на небезопасное HTTP-соединение")
            }
            val conn = openConnection(currentUrl).apply {
                instanceFollowRedirects = false
                if (forwardedCookies.isNotEmpty() && isGoogleDownloadHost(URL(currentUrl).host)) {
                    setRequestProperty("Cookie", forwardedCookies.joinToString("; "))
                }
            }
            val code = try {
                conn.connect()
                conn.responseCode
            } catch (error: Exception) {
                conn.disconnect()
                return DownloadResult.Error(error.message ?: "Ошибка загрузки APK")
            }
            if (isGoogleDownloadHost(URL(currentUrl).host)) {
                conn.headerFields["Set-Cookie"]?.forEach { cookie ->
                    val part = cookie.substringBefore(';')
                    if (part.isNotBlank()) forwardedCookies.add(part)
                }
            }
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank() || hop >= MAX_REDIRECTS) {
                    return DownloadResult.Error("Слишком много перенаправлений при загрузке APK")
                }
                val nextUrl = runCatching { URL(URL(currentUrl), location).toString() }.getOrNull()
                    ?: return DownloadResult.Error("Некорректная ссылка перенаправления APK")
                if (!isHttpsUrl(nextUrl)) return DownloadResult.Error("Скачивание APK по HTTP запрещено")
                if (!isGoogleDownloadHost(URL(nextUrl).host)) forwardedCookies.clear()
                currentUrl = nextUrl
                return@repeat
            }
            if (code !in 200..299) {
                conn.disconnect()
                return DownloadResult.Error("Сервер APK вернул HTTP $code")
            }
            val contentType = (conn.contentType ?: "").lowercase(Locale.ROOT)
            if (contentType.contains("text/html") || contentType.contains("text/plain")) {
                conn.disconnect()
                return DownloadResult.Error("Google Drive вернул HTML вместо APK")
            }
            return downloadFromConnection(conn, onProgress)
        }
        return DownloadResult.Error("Не удалось завершить перенаправление при загрузке APK")
    }

    private fun downloadFromConnection(
        conn: HttpURLConnection,
        onProgress: (Int) -> Unit
    ): DownloadResult {
        val total = conn.contentLengthLong
        if (total > MAX_APK_BYTES) {
            conn.disconnect()
            return DownloadResult.Error("APK превышает допустимый размер ${MAX_APK_BYTES / (1024L * 1024L)} МБ")
        }
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val outFile = File(dir, "kveli_update.apk")
        if (outFile.exists()) outFile.delete()

        return try {
            var exceedsSizeLimit = false
            val input = conn.inputStream
            input.use { stream ->
                FileOutputStream(outFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var downloaded = 0L
                    var lastPct = -1
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        downloaded += read
                        if (downloaded > MAX_APK_BYTES) {
                            exceedsSizeLimit = true
                            break
                        }
                        output.write(buffer, 0, read)
                        if (total > 0) {
                            val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                }
            }
            if (exceedsSizeLimit) {
                outFile.delete()
                DownloadResult.Error("APK превышает допустимый размер ${MAX_APK_BYTES / (1024L * 1024L)} МБ")
            } else if (!outFile.exists() || outFile.length() < 50_000L) {
                val size = outFile.takeIf { it.exists() }?.length() ?: 0L
                outFile.delete()
                DownloadResult.Error("Файл APK слишком маленький или поврежден ($size байт)")
            } else {
                onProgress(100)
                DownloadResult.Success(outFile)
            }
        } catch (error: Exception) {
            outFile.delete()
            DownloadResult.Error(error.message ?: "Ошибка сохранения APK")
        } finally {
            conn.disconnect()
        }
    }

    private fun extractDriveFileId(url: String): String? {
        Regex("""/file/d/([0-9A-Za-z_-]+)""").find(url)?.groupValues?.get(1)?.let { return it }
        Regex("""[?&]id=([0-9A-Za-z_-]+)""").find(url)?.groupValues?.get(1)?.let { return it }
        Regex("""/d/([0-9A-Za-z_-]+)""").find(url)?.groupValues?.get(1)?.let { return it }
        if (url.matches(Regex("""^[0-9A-Za-z_-]{20,}$"""))) return url
        return null
    }

    fun installApk(file: File, expectedInfo: UpdateInfo): InstallResult {
        val validationError = validateDownloadedApk(file, expectedInfo)
        if (validationError != null) return InstallResult.Error(validationError)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                val settings = Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                context.startActivity(settings)
                return InstallResult.PermissionRequired
            }

            val uri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            InstallResult.Started
        } catch (e: Exception) {
            InstallResult.Error(e.message ?: "Не удалось открыть установщик Android")
        }
    }

    private fun validateDownloadedApk(file: File, expected: UpdateInfo): String? {
        if (!file.isFile || file.length() < 50_000L) {
            return "Скачанный APK отсутствует или слишком мал (${file.length()} байт)"
        }
        if (file.length() > MAX_APK_BYTES) {
            return "Скачанный APK превышает допустимый размер ${MAX_APK_BYTES / (1024L * 1024L)} МБ"
        }

        try {
            ZipFile(file).use { archive ->
                val hasManifest = archive.getEntry("AndroidManifest.xml") != null
                val hasDex = archive.entries().asSequence().any { it.name.matches(Regex("classes(\\d*)\\.dex")) }
                if (!hasManifest || !hasDex) return "Файл не похож на полноценный Android APK"
            }
        } catch (_: Exception) {
            return "Скачанный APK повреждён: ZIP-архив не читается"
        }

        val archiveInfo = getArchivePackageInfo(file) ?: return "Android не смог прочитать манифест или подпись APK"
        if (archiveInfo.packageName != context.packageName || archiveInfo.packageName != expected.packageName) {
            return "APK относится к другому приложению (${archiveInfo.packageName})"
        }

        val archiveVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archiveInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            archiveInfo.versionCode.toLong()
        }
        if (archiveVersionCode != expected.versionCode.toLong()) {
            return "Версия APK не совпадает с version.json: ожидалась ${expected.versionCode}, получена $archiveVersionCode"
        }
        if (archiveVersionCode <= currentVersionCode().toLong()) {
            return "В APK нет более новой версии приложения"
        }
        if (expected.versionName.isNotBlank() && archiveInfo.versionName != expected.versionName) {
            return "Название версии APK не совпадает с version.json"
        }

        val installedInfo = getInstalledPackageInfo() ?: return "Не удалось проверить подпись установленного приложения"
        if (!hasCompatibleSigningCertificate(installedInfo, archiveInfo)) {
            return "Подпись APK не совпадает с установленным приложением. Установка заблокирована"
        }

        expected.sha256?.let { expectedHash ->
            val actualHash = runCatching { sha256(file) }.getOrElse {
                return "Не удалось проверить SHA-256 скачанного APK"
            }
            if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                return "SHA-256 APK не совпадает с version.json. Файл отклонен"
            }
        }
        return null
    }

    private fun getArchivePackageInfo(file: File): PackageInfo? {
        val flags = packageSignatureFlags()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
        }
    }

    private fun getInstalledPackageInfo(): PackageInfo? {
        val flags = packageSignatureFlags()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, flags)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun packageSignatureFlags(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        PackageManager.GET_SIGNING_CERTIFICATES
    } else {
        @Suppress("DEPRECATION")
        PackageManager.GET_SIGNATURES
    }

    private fun hasCompatibleSigningCertificate(installed: PackageInfo, candidate: PackageInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val installedSigning = installed.signingInfo ?: return false
            val candidateSigning = candidate.signingInfo ?: return false
            val installedCurrent = installedSigning.apkContentsSigners.map { sha256(it.toByteArray()) }.toSet()
            val candidateCurrent = candidateSigning.apkContentsSigners.map { sha256(it.toByteArray()) }.toSet()
            if (installedCurrent.isEmpty() || candidateCurrent.isEmpty()) return false
            if (installedSigning.hasMultipleSigners() || candidateSigning.hasMultipleSigners()) {
                return installedCurrent == candidateCurrent
            }
            if (installedCurrent == candidateCurrent) return true
            val candidateHistory = candidateSigning.signingCertificateHistory
                .map { sha256(it.toByteArray()) }
                .toSet()
            return installedCurrent.any { it in candidateHistory }
        }

        @Suppress("DEPRECATION")
        val installedSigners = installed.signatures?.map { sha256(it.toByteArray()) }?.toSet().orEmpty()
        @Suppress("DEPRECATION")
        val candidateSigners = candidate.signatures?.map { sha256(it.toByteArray()) }?.toSet().orEmpty()
        return installedSigners.isNotEmpty() && installedSigners == candidateSigners
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun resolveDriveUrl(url: String): String {
        val idFromPath = Regex("""/file/d/([0-9A-Za-z_-]+)""").find(url)?.groupValues?.get(1)
        if (idFromPath != null && !url.contains("export=download")) {
            return "https://drive.google.com/uc?export=download&id=$idFromPath"
        }
        val idFromQuery = Regex("""[?&]id=([0-9A-Za-z_-]+)""").find(url)?.groupValues?.get(1)
        if (idFromQuery != null && !url.contains("export=download")) {
            return "https://drive.google.com/uc?export=download&id=$idFromQuery"
        }
        return url
    }

    private fun readAtMost(stream: java.io.InputStream, maxBytes: Int): String =
        stream.use { input ->
            val output = java.io.ByteArrayOutputStream(minOf(maxBytes, 8192))
            val buffer = ByteArray(8192)
            var remaining = maxBytes
            while (remaining > 0) {
                val count = input.read(buffer, 0, minOf(buffer.size, remaining))
                if (count < 0) break
                if (count == 0) continue
                output.write(buffer, 0, count)
                remaining -= count
            }
            output.toString(Charsets.UTF_8.name())
        }

    private fun isHttpsUrl(value: String): Boolean = runCatching {
        val url = URL(value)
        url.protocol.equals("https", ignoreCase = true) && !url.host.isNullOrBlank() && url.userInfo == null
    }.getOrDefault(false)

    private fun isGoogleDownloadHost(host: String): Boolean {
        val normalized = host.lowercase(Locale.ROOT)
        return normalized == "google.com" || normalized.endsWith(".google.com") ||
            normalized == "googleusercontent.com" || normalized.endsWith(".googleusercontent.com")
    }

    private fun openConnection(urlStr: String): HttpURLConnection {
        require(isHttpsUrl(urlStr)) { "Разрешены только HTTPS-соединения" }
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT
        conn.readTimeout = READ_TIMEOUT
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("User-Agent", "KveliDelivery-UpdateChecker/1.0")
        return conn
    }

    private fun httpGetString(urlStr: String): String? {
        var currentUrl = urlStr
        repeat(MAX_REDIRECTS + 1) { hop ->
            if (!isHttpsUrl(currentUrl)) return null
            val conn = openConnection(currentUrl)
            try {
                conn.connect()
                val status = conn.responseCode
                if (status in 300..399) {
                    val location = conn.getHeaderField("Location") ?: return null
                    if (hop >= MAX_REDIRECTS) return null
                    currentUrl = URL(URL(currentUrl), location).toString()
                    if (!isHttpsUrl(currentUrl)) return null
                    return@repeat
                }
                if (status !in 200..299 || conn.contentLengthLong > MAX_METADATA_BYTES) return null
                val output = StringBuilder()
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buffer = CharArray(8192)
                    while (output.length < MAX_METADATA_BYTES) {
                        val count = reader.read(buffer, 0, minOf(buffer.size, MAX_METADATA_BYTES.toInt() - output.length))
                        if (count < 0) break
                        output.append(buffer, 0, count)
                    }
                    if (reader.read() != -1) return null
                }
                return output.toString()
            } finally {
                conn.disconnect()
            }
        }
        return null
    }
}
