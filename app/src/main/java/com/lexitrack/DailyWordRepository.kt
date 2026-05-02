package com.lexitrack

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.random.Random

data class TargetWordUsage(
    val word: String,
    val count: Int,
    val lastUsedAtMillis: Long?
)

data class DailyProgress(
    val targetWords: List<String>,
    val usage: List<TargetWordUsage>,
    val usedUniqueCount: Int,
    val goalCount: Int,
    val goalAchieved: Boolean,
    val streakDays: Int
)

class DailyWordRepository(
    context: Context,
    private val supabaseService: SupabaseService = LexiTrackSupabase.service
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getTodayProgress(): DailyProgress {
        ensureCurrentDate()
        val today = todayKey()
        val words = getTargetWords(today)
        val counts = getUsageCounts(today)
        val logs = getUsageLogs(today)
        val goalCount = dailyGoalFor(words.size)
        val usage = words.map { word ->
            TargetWordUsage(
                word = word,
                count = counts.optInt(word, 0),
                lastUsedAtMillis = logs.lastUsedAtMillis(word)
            )
        }
        val usedUniqueCount = usage.count { it.count > 0 }

        return DailyProgress(
            targetWords = words,
            usage = usage,
            usedUniqueCount = usedUniqueCount,
            goalCount = goalCount,
            goalAchieved = isGoalAchieved(today),
            streakDays = calculateCurrentStreak()
        )
    }

    fun getTodayTargetWords(): List<String> {
        ensureCurrentDate()
        return getTargetWords(todayKey())
    }

    fun isGoalAchieved(): Boolean {
        ensureCurrentDate()
        return isGoalAchieved(todayKey())
    }

    fun currentStreakDays(): Int {
        ensureCurrentDate()
        return calculateCurrentStreak()
    }

    fun addTargetWord(rawWord: String) {
        ensureCurrentDate()
        val normalized = normalizeWord(rawWord) ?: return
        val today = todayKey()
        val words = getTargetWords(today).toMutableList()
        if (normalized !in words) {
            words.add(normalized)
            saveTargetWords(today, words)
        }
    }

    fun addTargetWords(rawWords: List<String>) {
        ensureCurrentDate()
        val today = todayKey()
        val words = getTargetWords(today).toMutableList()
        rawWords.mapNotNull(::normalizeWord).forEach { normalized ->
            if (normalized !in words) {
                words.add(normalized)
            }
        }
        saveTargetWords(today, words)
    }

    fun getTodayWordPicks(userId: String?, count: Int = DEFAULT_DAILY_PICK_COUNT): List<DailyWordPick> {
        ensureCurrentDate()
        val seedKey = "${userId ?: localInstallId()}:${todayKey()}"
        val random = Random(seedKey.hashCode())
        return DailyWordBank.words
            .groupBy { it.level }
            .toSortedMap(compareByDescending { it })
            .values
            .flatMap { levelWords -> levelWords.shuffled(random) }
            .take(count)
    }

    fun removeTargetWord(word: String) {
        ensureCurrentDate()
        val today = todayKey()
        val normalized = normalizeWord(word) ?: return
        val words = getTargetWords(today).filterNot { it == normalized }
        saveTargetWords(today, words)
    }

    fun recordTextUsage(text: String, source: String = SOURCE_ANDROID): Map<String, Int> {
        ensureCurrentDate()
        val targetWords = getTodayTargetWords()
        if (targetWords.isEmpty()) return emptyMap()

        val wordsInText = extractWords(text)
        if (wordsInText.isEmpty()) return emptyMap()

        val matches = targetWords.associateWith { targetWord ->
            wordsInText.count { typedWord -> typedWord == targetWord }
        }.filterValues { count -> count > 0 }

        if (matches.isNotEmpty()) {
            appendUsage(todayKey(), matches, source)
        }

        return matches
    }

    fun clearTodayUsage() {
        ensureCurrentDate()
        val today = todayKey()
        prefs.edit()
            .remove(usageCountsKey(today))
            .remove(usageLogKey(today))
            .apply()
    }

    fun resetTodayForTesting() {
        ensureCurrentDate()
        val today = todayKey()
        prefs.edit()
            .remove(targetWordsKey(today))
            .remove(usageCountsKey(today))
            .remove(usageLogKey(today))
            .apply()
    }

    fun ensureCurrentDate(): Boolean {
        val today = todayKey()
        val previousDate = prefs.getString(KEY_ACTIVE_DATE, null)
        if (previousDate == today) return false

        prefs.edit()
            .putString(KEY_ACTIVE_DATE, today)
            .apply()
        return previousDate != null
    }

    suspend fun fetchTodayTargetWordsFromSupabase(): List<String> {
        ensureCurrentDate()
        val userId = currentUserId() ?: return getTodayTargetWords()
        return try {
            val cloudWords = supabaseService.fetchTargetWords(userId = userId, date = todayKey())
            val words = cloudWords.orEmpty().mapNotNull(::normalizeWord).distinct()
            if (cloudWords != null) {
                saveTargetWords(todayKey(), words)
            }
            words
        } catch (_: Exception) {
            getTodayTargetWords()
        }
    }

    suspend fun fetchTargetsFromSupabase(): List<String> =
        fetchTodayTargetWordsFromSupabase()

    suspend fun upsertTodayTargetWordsToSupabase(): Boolean {
        ensureCurrentDate()
        val userId = currentUserId() ?: return false
        return try {
            supabaseService.upsertTargetWords(
                userId = userId,
                date = todayKey(),
                words = getTodayTargetWords()
            )
            true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun sendUsageEvent(word: String, count: Int, platform: String = SOURCE_ANDROID): Boolean {
        ensureCurrentDate()
        val normalized = normalizeWord(word) ?: return false
        if (count <= 0 || normalized !in getTodayTargetWords()) return false

        val event = PendingUsageEvent(
            date = todayKey(),
            word = normalized,
            count = count,
            platform = platform,
            timestamp = Instant.now().toString()
        )

        return if (sendUsageEventToSupabase(event)) {
            true
        } else {
            enqueuePendingUsage(event)
            false
        }
    }

    suspend fun uploadToSupabase(
        matches: Map<String, Int>,
        platform: String = SOURCE_ANDROID
    ): Boolean {
        if (matches.isEmpty()) return true
        val uploadResults = matches.map { (word, count) ->
            sendUsageEvent(word = word, count = count, platform = platform)
        }
        return uploadResults.all { uploaded -> uploaded }
    }

    suspend fun syncPendingUsageEvents(): Int {
        ensureCurrentDate()
        val pending = getPendingUsageEvents()
        if (pending.isEmpty()) return 0

        val remaining = mutableListOf<PendingUsageEvent>()
        var syncedCount = 0
        pending.forEach { event ->
            if (sendUsageEventToSupabase(event)) {
                syncedCount += 1
            } else {
                remaining.add(event)
            }
        }
        savePendingUsageEvents(remaining)
        return syncedCount
    }

    fun pendingUsageEventCountForTesting(): Int =
        getPendingUsageEvents().size

    suspend fun cloudGoalAchievedToday(): Boolean {
        val words = fetchTodayTargetWordsFromSupabase()
        if (words.isEmpty()) return isGoalAchieved()

        val userId = currentUserId() ?: return isGoalAchieved()
        return try {
            val usageRows = supabaseService.fetchUsageSummaries(userId = userId, date = todayKey())

            val countsByWord = usageRows
                .groupBy { it.word }
                .mapValues { entry -> entry.value.sumOf { it.count } }
            val usedUnique = words.count { word -> countsByWord.getOrDefault(word, 0) > 0 }
            usedUnique >= dailyGoalFor(words.size)
        } catch (_: Exception) {
            isGoalAchieved()
        }
    }

    suspend fun cloudCurrentStreakDays(): Int {
        val userId = currentUserId() ?: return currentStreakDays()
        return try {
            val dailyRows = supabaseService.fetchDailyGoals(userId).associateBy { it.date }
            val usageRows = supabaseService.fetchUsageSummaries(userId).groupBy { it.date }

            var streak = 0
            var date = LocalDate.now()
            while (true) {
                val dateKey = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
                val targetWords = dailyRows[dateKey]?.targetWords.orEmpty().mapNotNull(::normalizeWord).distinct()
                if (targetWords.isEmpty()) break

                val counts = usageRows[dateKey].orEmpty()
                    .groupBy { it.word }
                    .mapValues { entry -> entry.value.sumOf { it.count } }
                val usedUnique = targetWords.count { word -> counts.getOrDefault(word, 0) > 0 }
                if (usedUnique < dailyGoalFor(targetWords.size)) break

                streak += 1
                date = date.minusDays(1)
            }
            streak
        } catch (_: Exception) {
            currentStreakDays()
        }
    }

    private fun appendUsage(dateKey: String, matches: Map<String, Int>, source: String) {
        val now = System.currentTimeMillis()
        val counts = getUsageCounts(dateKey)
        val logs = getUsageLogs(dateKey)

        matches.forEach { (word, count) ->
            counts.put(word, counts.optInt(word, 0) + count)
            repeat(count) {
                logs.put(
                    JSONObject()
                        .put("word", word)
                        .put("source", source)
                        .put("timestamp", now)
                )
            }
        }

        prefs.edit()
            .putString(usageCountsKey(dateKey), counts.toString())
            .putString(usageLogKey(dateKey), logs.toString())
            .apply()
    }

    private suspend fun sendUsageEventToSupabase(event: PendingUsageEvent): Boolean {
        val userId = currentUserId() ?: return false
        return try {
            supabaseService.uploadUsage(
                UsageUpload(
                    userId = userId,
                    date = event.date,
                    platform = event.platform,
                    word = event.word,
                    count = event.count,
                    timestamp = event.timestamp
                )
            )
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun enqueuePendingUsage(event: PendingUsageEvent) {
        val pending = getPendingUsageEvents().toMutableList()
        pending.add(event)
        savePendingUsageEvents(pending)
    }

    private fun getPendingUsageEvents(): List<PendingUsageEvent> {
        val array = JSONArray(prefs.getString(KEY_PENDING_USAGE, "[]") ?: "[]")
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let { json ->
                PendingUsageEvent(
                    date = json.optString("date"),
                    word = json.optString("word"),
                    count = json.optInt("count"),
                    platform = json.optString("platform", SOURCE_ANDROID),
                    timestamp = json.optString("timestamp")
                )
            }
        }.filter { event ->
            event.date.isNotBlank() && event.word.isNotBlank() && event.count > 0 && event.timestamp.isNotBlank()
        }
    }

    private fun savePendingUsageEvents(events: List<PendingUsageEvent>) {
        val array = JSONArray()
        events.forEach { event ->
            array.put(
                JSONObject()
                    .put("date", event.date)
                    .put("word", event.word)
                    .put("count", event.count)
                    .put("platform", event.platform)
                    .put("timestamp", event.timestamp)
            )
        }
        prefs.edit().putString(KEY_PENDING_USAGE, array.toString()).apply()
    }

    private fun currentUserId(): String? =
        supabaseService.currentUserId()

    private fun calculateCurrentStreak(): Int {
        var streak = 0
        var date = LocalDate.now()
        while (true) {
            val key = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
            if (!isGoalAchieved(key)) break
            streak += 1
            date = date.minusDays(1)
        }
        return streak
    }

    private fun isGoalAchieved(dateKey: String): Boolean {
        val targetWords = getTargetWords(dateKey)
        if (targetWords.isEmpty()) return false

        val required = dailyGoalFor(targetWords.size)
        val counts = getUsageCounts(dateKey)
        val usedUnique = targetWords.count { word -> counts.optInt(word, 0) > 0 }
        return usedUnique >= required
    }

    private fun dailyGoalFor(targetWordCount: Int): Int =
        minOf(DEFAULT_GOAL_COUNT, targetWordCount)

    private fun getTargetWords(dateKey: String): List<String> {
        val array = JSONArray(prefs.getString(targetWordsKey(dateKey), "[]") ?: "[]")
        return (0 until array.length()).mapNotNull { index ->
            normalizeWord(array.optString(index))
        }
    }

    private fun saveTargetWords(dateKey: String, words: List<String>) {
        val array = JSONArray()
        words.distinct().forEach { array.put(it) }
        prefs.edit().putString(targetWordsKey(dateKey), array.toString()).apply()
    }

    private fun getUsageCounts(dateKey: String): JSONObject =
        JSONObject(prefs.getString(usageCountsKey(dateKey), "{}") ?: "{}")

    private fun getUsageLogs(dateKey: String): JSONArray =
        JSONArray(prefs.getString(usageLogKey(dateKey), "[]") ?: "[]")

    private fun localInstallId(): String {
        val existingId = prefs.getString(KEY_LOCAL_INSTALL_ID, null)
        if (!existingId.isNullOrBlank()) return existingId

        val newId = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_LOCAL_INSTALL_ID, newId).apply()
        return newId
    }

    private fun JSONArray.lastUsedAtMillis(word: String): Long? {
        for (index in length() - 1 downTo 0) {
            val entry = optJSONObject(index) ?: continue
            if (entry.optString("word") == word) return entry.optLong("timestamp")
        }
        return null
    }

    private fun extractWords(text: String): List<String> =
        WORD_PATTERN.findAll(text.lowercase()).map { it.value }.toList()

    private fun normalizeWord(word: String): String? =
        WORD_PATTERN.find(word.trim().lowercase())?.value

    private fun todayKey(): String = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)

    private fun targetWordsKey(dateKey: String) = "target_words_$dateKey"
    private fun usageCountsKey(dateKey: String) = "usage_counts_$dateKey"
    private fun usageLogKey(dateKey: String) = "usage_log_$dateKey"

    companion object {
        private const val PREFS_NAME = "lexitrack_daily_words"
        private const val KEY_ACTIVE_DATE = "active_date"
        private const val KEY_PENDING_USAGE = "pending_usage_events"
        private const val KEY_LOCAL_INSTALL_ID = "local_install_id"
        private const val SOURCE_ANDROID = "Android"
        private const val DEFAULT_GOAL_COUNT = 3
        private const val DEFAULT_DAILY_PICK_COUNT = 5
        private val WORD_PATTERN = Regex("[\\p{L}][\\p{L}'-]*")
    }
}

private data class PendingUsageEvent(
    val date: String,
    val word: String,
    val count: Int,
    val platform: String,
    val timestamp: String
)
