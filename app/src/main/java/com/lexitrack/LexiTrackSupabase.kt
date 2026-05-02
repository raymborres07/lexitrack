package com.lexitrack

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.providers.builtin.Email
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.query.Columns
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

interface SupabaseService {
    fun currentUserId(): String?
    suspend fun signIn(email: String, password: String)
    suspend fun signUp(email: String, password: String)
    suspend fun signOut()
    suspend fun fetchTargetWords(userId: String, date: String): List<String>?
    suspend fun upsertTargetWords(userId: String, date: String, words: List<String>)
    suspend fun uploadUsage(event: UsageUpload)
    suspend fun fetchUsageSummaries(userId: String, date: String? = null): List<UsageSummaryRow>
    suspend fun fetchDailyGoals(userId: String): List<DailyGoalRow>
}

object LexiTrackSupabase {
    /*
     * Replace these with your Supabase project URL and publishable key.
     * In a full Android project, prefer BuildConfig fields rather than hardcoding.
     */
    private const val SUPABASE_URL = "https://odznkcadkdmkhejdxaqi.supabase.co"
    private const val SUPABASE_PUBLISHABLE_KEY = "sb_publishable_JtMgjwL5U7Jkm1QK7P4k3g_IMpqgKyE"

    val client: SupabaseClient by lazy {
        createSupabaseClient(
            supabaseUrl = SUPABASE_URL,
            supabaseKey = SUPABASE_PUBLISHABLE_KEY
        ) {
            install(Auth)
            install(Postgrest)
        }
    }

    val service: SupabaseService by lazy {
        RealSupabaseService(client)
    }
}

class RealSupabaseService(
    private val client: SupabaseClient
) : SupabaseService {
    override fun currentUserId(): String? =
        client.auth.currentUserOrNull()?.id

    override suspend fun signIn(email: String, password: String) {
        client.auth.signInWith(Email) {
            this.email = email
            this.password = password
        }
    }

    override suspend fun signUp(email: String, password: String) {
        client.auth.signUpWith(Email) {
            this.email = email
            this.password = password
        }
    }

    override suspend fun signOut() {
        client.auth.signOut()
    }

    override suspend fun fetchTargetWords(userId: String, date: String): List<String>? =
        client.from("daily_words")
            .select {
                filter {
                    eq("user_id", userId)
                    eq("date", date)
                }
                limit(1)
            }
            .decodeList<DailyWordsRow>()
            .firstOrNull()
            ?.targetWords

    override suspend fun upsertTargetWords(userId: String, date: String, words: List<String>) {
        client.from("daily_words").upsert(
            DailyWordsRow(
                userId = userId,
                date = date,
                targetWords = words
            )
        ) {
            onConflict = "user_id,date"
        }
    }

    override suspend fun uploadUsage(event: UsageUpload) {
        client.from("daily_usage").insert(
            DailyUsageRow(
                userId = event.userId,
                date = event.date,
                platform = event.platform,
                word = event.word,
                count = event.count,
                timestamp = event.timestamp
            )
        )
    }

    override suspend fun fetchUsageSummaries(userId: String, date: String?): List<UsageSummaryRow> =
        client.from("daily_usage")
            .select(columns = Columns.list("date, word, count")) {
                filter {
                    eq("user_id", userId)
                    if (date != null) {
                        eq("date", date)
                    }
                }
            }
            .decodeList<UsageSummaryRow>()

    override suspend fun fetchDailyGoals(userId: String): List<DailyGoalRow> =
        client.from("daily_words")
            .select(columns = Columns.list("date, target_words")) {
                filter {
                    eq("user_id", userId)
                }
            }
            .decodeList<DailyGoalRow>()
}

data class UsageUpload(
    val userId: String,
    val date: String,
    val platform: String,
    val word: String,
    val count: Int,
    val timestamp: String
)

@Serializable
data class DailyWordsRow(
    @SerialName("user_id") val userId: String,
    val date: String,
    @SerialName("target_words") val targetWords: List<String>
)

@Serializable
data class DailyUsageRow(
    @SerialName("user_id") val userId: String,
    val date: String,
    val platform: String,
    val word: String,
    val count: Int,
    val timestamp: String
)

@Serializable
data class DailyGoalRow(
    val date: String,
    @SerialName("target_words") val targetWords: List<String> = emptyList()
)

@Serializable
data class UsageSummaryRow(
    val date: String,
    val word: String,
    val count: Int
)
