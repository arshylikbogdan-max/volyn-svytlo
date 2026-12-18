package ua.volyn.svitlo.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import ua.volyn.svitlo.BuildConfig
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.LocalDate

class ScheduleRepository(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun loadSettings(): AppSettings {
        val storedUrl = prefs.getString(KEY_DATA_URL, null)
        val effectiveUrl = if (!storedUrl.isNullOrBlank()) {
            storedUrl
        } else {
            BuildConfig.DEFAULT_SCHEDULE_URL
        }

        val queuesJson = prefs.getString(KEY_SAVED_QUEUES, null)
        val parsedQueues = parseSavedQueues(queuesJson)
        val finalQueues = if (parsedQueues.isEmpty()) {
            listOf(SavedQueue(code = "1.1", label = "Дім", notifyEnabled = true))
        } else {
            parsedQueues
        }

        val savedSelected = prefs.getString(KEY_SELECTED_QUEUE, finalQueues.first().code)
            ?: finalQueues.first().code
        val validSelected = if (finalQueues.any { it.code == savedSelected }) {
            savedSelected
        } else {
            finalQueues.first().code
        }

        return AppSettings(
            dataUrl = effectiveUrl,
            savedQueues = finalQueues,
            selectedQueueCode = validSelected,
            leadMinutes = prefs.getInt(KEY_LEAD_MINUTES, 15),
            notifyBeforeOff = prefs.getBoolean(KEY_NOTIFY_OFF, true),
            notifyBeforeOn = prefs.getBoolean(KEY_NOTIFY_ON, true),
            notifyOnUpdate = prefs.getBoolean(KEY_NOTIFY_UPDATE, true),
            quietHoursEnabled = prefs.getBoolean(KEY_QUIET_ENABLED, true),
            quietStartHour = prefs.getInt(KEY_QUIET_START, 23),
            quietEndHour = prefs.getInt(KEY_QUIET_END, 7),
            themeMode = prefs.getInt(KEY_THEME_MODE, 0),
            batteryAlertEnabled = prefs.getBoolean(KEY_BATTERY_ALERT_ENABLED, true),
            batteryThresholdPercent = prefs.getInt(KEY_BATTERY_THRESHOLD, 40),
            persistentNotificationEnabled = prefs.getBoolean(KEY_PERSISTENT_NOTIF, false)
        )
    }

    fun saveSettings(settings: AppSettings) {
        val arr = JSONArray()
        settings.savedQueues.forEach { q ->
            val obj = JSONObject()
            obj.put("code", q.code)
            obj.put("label", q.label)
            obj.put("notifyEnabled", q.notifyEnabled)
            arr.put(obj)
        }
        prefs.edit()
            .putString(KEY_DATA_URL, settings.dataUrl.trim())
            .putString(KEY_SAVED_QUEUES, arr.toString())
            .putString(KEY_SELECTED_QUEUE, settings.selectedQueueCode)
            .putInt(KEY_LEAD_MINUTES, settings.leadMinutes)
            .putBoolean(KEY_NOTIFY_OFF, settings.notifyBeforeOff)
            .putBoolean(KEY_NOTIFY_ON, settings.notifyBeforeOn)
            .putBoolean(KEY_NOTIFY_UPDATE, settings.notifyOnUpdate)
            .putBoolean(KEY_QUIET_ENABLED, settings.quietHoursEnabled)
            .putInt(KEY_QUIET_START, settings.quietStartHour)
            .putInt(KEY_QUIET_END, settings.quietEndHour)
            .putInt(KEY_THEME_MODE, settings.themeMode)
            .putBoolean(KEY_BATTERY_ALERT_ENABLED, settings.batteryAlertEnabled)
            .putInt(KEY_BATTERY_THRESHOLD, settings.batteryThresholdPercent)
            .putBoolean(KEY_PERSISTENT_NOTIF, settings.persistentNotificationEnabled)
            .apply()
    }

    fun loadWidgetConfig(appWidgetId: Int): WidgetConfig {
        val qCode = prefs.getString("${KEY_WIDGET_QUEUE_PREFIX}$appWidgetId", "") ?: ""
        val style = prefs.getInt("${KEY_WIDGET_STYLE_PREFIX}$appWidgetId", 0)
        return WidgetConfig(queueCode = qCode, style = style)
    }

    fun saveWidgetConfig(appWidgetId: Int, config: WidgetConfig) {
        prefs.edit()
            .putString("${KEY_WIDGET_QUEUE_PREFIX}$appWidgetId", config.queueCode)
            .putInt("${KEY_WIDGET_STYLE_PREFIX}$appWidgetId", config.style)
            .apply()
    }

    fun deleteWidgetConfig(appWidgetId: Int) {
        prefs.edit()
            .remove("${KEY_WIDGET_QUEUE_PREFIX}$appWidgetId")
            .remove("${KEY_WIDGET_STYLE_PREFIX}$appWidgetId")
            .apply()
    }

    fun getLastDiffText(): String? = prefs.getString(KEY_LAST_DIFF_TEXT, null)?.takeIf { it.isNotBlank() }

    fun getLastDiffMillis(): Long = prefs.getLong(KEY_LAST_DIFF_MILLIS, 0L)

    fun clearLastDiff() {
        prefs.edit()
            .remove(KEY_LAST_DIFF_TEXT)
            .remove(KEY_LAST_DIFF_MILLIS)
            .apply()
    }

    fun getLastBatteryAlertKey(): String = prefs.getString(KEY_LAST_BATTERY_ALERT, "") ?: ""

    fun setLastBatteryAlertKey(key: String) {
        prefs.edit().putString(KEY_LAST_BATTERY_ALERT, key).apply()
    }

    fun getLastSyncMillis(): Long = prefs.getLong(KEY_LAST_SYNC_MILLIS, 0L)

    fun loadCachedSchedule(): ScheduleData {
        val raw = prefs.getString(KEY_CACHED_JSON, null)
        if (!raw.isNullOrBlank()) {
            try {
                return parseScheduleJson(raw)
            } catch (_: Exception) {
                // Повертаємо резервний шаблон нижче
            }
        }
        return createFallbackSchedule()
    }

    suspend fun fetchLatestSchedule(): Result<FetchResult> = withContext(Dispatchers.IO) {
        val settings = loadSettings()
        val targetUrl = settings.dataUrl.trim()
        if (targetUrl.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("Не вказано посилання на schedule.json у налаштуваннях.")
            )
        }

        try {
            val previousSchedule = prefs.getString(KEY_CACHED_JSON, null)?.let {
                try { parseScheduleJson(it) } catch (_: Exception) { null }
            }

            val cacheBuster = if (targetUrl.contains("?")) "&" else "?"
            val finalUrl = "${targetUrl}${cacheBuster}t=${System.currentTimeMillis()}"
            val connection = (URL(finalUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 15_000
                requestMethod = "GET"
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "VolynSvitlo-Android/1.1")
            }

            val code = connection.responseCode
            if (code !in 200..299) {
                connection.disconnect()
                return@withContext Result.failure(
                    IllegalStateException("Сервер повернув код $code")
                )
            }

            val body = BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use {
                it.readText()
            }
            connection.disconnect()

            val parsed = parseScheduleJson(body)
            val newHash = computeScheduleHash(parsed)
            val oldHash = prefs.getString(KEY_SCHEDULE_HASH, null)
            val changed = oldHash != null && oldHash != newHash

            val diffSummary = if (changed) {
                ScheduleCalculator.computeScheduleDiff(previousSchedule, parsed, settings.savedQueues)
            } else {
                null
            }

            val editor = prefs.edit()
                .putString(KEY_CACHED_JSON, body)
                .putString(KEY_SCHEDULE_HASH, newHash)
                .putLong(KEY_LAST_SYNC_MILLIS, System.currentTimeMillis())

            if (!diffSummary.isNullOrBlank()) {
                editor.putString(KEY_LAST_DIFF_TEXT, diffSummary)
                editor.putLong(KEY_LAST_DIFF_MILLIS, System.currentTimeMillis())
            }
            editor.apply()

            Result.success(
                FetchResult(
                    schedule = parsed,
                    changed = changed,
                    diffSummary = diffSummary,
                    fromCache = false
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun downloadBitmap(imageUrl: String): Result<Bitmap> = withContext(Dispatchers.IO) {
        try {
            val connection = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 20_000
                requestMethod = "GET"
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 15; Pixel) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"
                )
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                connection.disconnect()
                return@withContext Result.failure(IllegalStateException("Помилка завантаження ($code)"))
            }
            val bitmap = connection.inputStream.use { stream ->
                BitmapFactory.decodeStream(stream)
            }
            connection.disconnect()
            if (bitmap != null) {
                Result.success(bitmap)
            } else {
                Result.failure(IllegalStateException("Не вдалося декодувати зображення"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun parseSavedQueues(raw: String?): List<SavedQueue> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<SavedQueue>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val code = obj.optString("code", "").trim()
                if (code in ALL_SUBQUEUES) {
                    list.add(
                        SavedQueue(
                            code = code,
                            label = obj.optString("label", "Підчерга $code").ifBlank { "Підчерга $code" },
                            notifyEnabled = obj.optBoolean("notifyEnabled", true)
                        )
                    )
                }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseScheduleJson(raw: String): ScheduleData {
        val root = JSONObject(raw)
        val images = mutableListOf<OfficialImage>()
        val imgArr = root.optJSONArray("official_images")
        if (imgArr != null) {
            for (i in 0 until imgArr.length()) {
                val item = imgArr.optJSONObject(i) ?: continue
                val url = item.optString("url", "").trim()
                if (url.isNotEmpty()) {
                    images.add(
                        OfficialImage(
                            title = item.optString("title", "Офіційний графік #${i + 1}"),
                            url = url
                        )
                    )
                }
            }
        }

        val daysObj = root.optJSONObject("days") ?: JSONObject()
        val todayDateFallback = LocalDate.now(ScheduleCalculator.KYIV_ZONE).toString()
        val tomorrowDateFallback = LocalDate.now(ScheduleCalculator.KYIV_ZONE).plusDays(1).toString()

        val today = parseDay(daysObj.optJSONObject("today"), todayDateFallback, "Сьогодні")
        val tomorrow = parseDay(daysObj.optJSONObject("tomorrow"), tomorrowDateFallback, "Завтра")

        return ScheduleData(
            region = root.optString("region", "Волинська область"),
            operator = root.optString("operator", "ПрАТ «Волиньобленерго»"),
            sourceUrl = root.optString("source_url", BuildConfig.OFFICIAL_SITE_URL),
            dataSource = root.optString("data_source", "energy.volyn.ua"),
            updatedAt = root.optString("updated_at", ""),
            statusMessage = root.optString("status_message", ""),
            officialImages = images,
            today = today,
            tomorrow = tomorrow
        )
    }

    private fun parseDay(obj: JSONObject?, fallbackDate: String, fallbackLabel: String): DaySchedule {
        if (obj == null) {
            return DaySchedule(
                date = fallbackDate,
                label = fallbackLabel,
                available = false,
                queues = ALL_SUBQUEUES.associateWith { List(48) { 0 } }
            )
        }
        val queuesObj = obj.optJSONObject("queues") ?: JSONObject()
        val queuesMap = mutableMapOf<String, List<Int>>()
        ALL_SUBQUEUES.forEach { qCode ->
            val arr = queuesObj.optJSONArray(qCode)
            if (arr != null && arr.length() == 48) {
                val slots = List(48) { idx -> arr.optInt(idx, 0) }
                queuesMap[qCode] = slots
            } else {
                queuesMap[qCode] = List(48) { 0 }
            }
        }
        return DaySchedule(
            date = obj.optString("date", fallbackDate),
            label = obj.optString("label", fallbackLabel),
            available = obj.optBoolean("available", false),
            queues = queuesMap
        )
    }

    private fun computeScheduleHash(schedule: ScheduleData): String {
        val sb = StringBuilder()
        sb.append(schedule.today.date).append('|').append(schedule.today.available).append('|')
        ALL_SUBQUEUES.forEach { q ->
            sb.append(q).append(':').append(schedule.today.queues[q]?.joinToString("")).append(';')
        }
        sb.append(schedule.tomorrow.date).append('|').append(schedule.tomorrow.available).append('|')
        ALL_SUBQUEUES.forEach { q ->
            sb.append(q).append(':').append(schedule.tomorrow.queues[q]?.joinToString("")).append(';')
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(sb.toString().toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun createFallbackSchedule(): ScheduleData {
        val today = LocalDate.now(ScheduleCalculator.KYIV_ZONE)
        val emptyMap = ALL_SUBQUEUES.associateWith { List(48) { 0 } }
        return ScheduleData(
            region = "Волинська область",
            operator = "ПрАТ «Волиньобленерго»",
            sourceUrl = BuildConfig.OFFICIAL_SITE_URL,
            dataSource = "Кеш порожній",
            updatedAt = "",
            statusMessage = "Натисніть «Оновити» для завантаження графіка",
            officialImages = emptyList(),
            today = DaySchedule(today.toString(), "Сьогодні", false, emptyMap),
            tomorrow = DaySchedule(today.plusDays(1).toString(), "Завтра", false, emptyMap)
        )
    }

    companion object {
        private const val PREFS_NAME = "volyn_svitlo_prefs"
        private const val KEY_DATA_URL = "data_url"
        private const val KEY_SAVED_QUEUES = "saved_queues"
        private const val KEY_SELECTED_QUEUE = "selected_queue"
        private const val KEY_LEAD_MINUTES = "lead_minutes"
        private const val KEY_NOTIFY_OFF = "notify_before_off"
        private const val KEY_NOTIFY_ON = "notify_before_on"
        private const val KEY_NOTIFY_UPDATE = "notify_on_update"
        private const val KEY_QUIET_ENABLED = "quiet_hours_enabled"
        private const val KEY_QUIET_START = "quiet_start_hour"
        private const val KEY_QUIET_END = "quiet_end_hour"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_BATTERY_ALERT_ENABLED = "battery_alert_enabled"
        private const val KEY_BATTERY_THRESHOLD = "battery_threshold"
        private const val KEY_PERSISTENT_NOTIF = "persistent_notif_enabled"
        private const val KEY_CACHED_JSON = "cached_schedule_json"
        private const val KEY_SCHEDULE_HASH = "cached_schedule_hash"
        private const val KEY_LAST_SYNC_MILLIS = "last_sync_millis"
        private const val KEY_LAST_DIFF_TEXT = "last_diff_text"
        private const val KEY_LAST_DIFF_MILLIS = "last_diff_millis"
        private const val KEY_LAST_BATTERY_ALERT = "last_battery_alert_key"
        private const val KEY_WIDGET_QUEUE_PREFIX = "widget_queue_"
        private const val KEY_WIDGET_STYLE_PREFIX = "widget_style_"
    }
}
