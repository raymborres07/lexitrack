package com.lexitrack

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import kotlinx.coroutines.launch

/*
 * Smoke test:
 * 1. Launch LexiTrack, sign in with a Supabase email/password account, and confirm
 *    the auth card changes to "Supabase account connected".
 * 2. Add today's target words, then close and reopen the app to confirm the words
 *    are restored from local storage and synced to Supabase.
 * 3. Enable the accessibility service, type the target words in another app, and
 *    return to LexiTrack.
 * 4. Confirm "Words used today: X/Y", goal status, and streak update locally.
 * 5. Reopen the app after sync and confirm cloud goal status and streak still match.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            LexiTrackTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    DailyWordsScreen(
                        repository = DailyWordRepository(this),
                        onOpenAccessibilitySettings = {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DailyWordsScreen(
    repository: DailyWordRepository,
    supabaseService: SupabaseService = LexiTrackSupabase.service,
    onOpenAccessibilitySettings: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var draftWord by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf(repository.getTodayProgress()) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var authMessage by remember { mutableStateOf<String?>(null) }
    var authInProgress by remember { mutableStateOf(false) }
    var isAuthenticated by remember {
        mutableStateOf(supabaseService.currentUserId() != null)
    }
    var dailyWordPicks by remember {
        mutableStateOf(repository.getTodayWordPicks(supabaseService.currentUserId()))
    }
    var cloudGoalAchieved by remember { mutableStateOf<Boolean?>(null) }
    var cloudStreakDays by remember { mutableStateOf<Int?>(null) }

    fun refresh() {
        progress = repository.getTodayProgress()
    }

    fun refreshCloudState() {
        refresh()
        if (!isAuthenticated) {
            cloudGoalAchieved = null
            cloudStreakDays = null
            return
        }

        scope.launch {
            repository.syncPendingUsageEvents()
            repository.fetchTodayTargetWordsFromSupabase()
            cloudGoalAchieved = repository.cloudGoalAchievedToday()
            cloudStreakDays = repository.cloudCurrentStreakDays()
            refresh()
        }
    }

    fun syncTodayTargets() {
        if (isAuthenticated) {
            scope.launch {
                repository.upsertTodayTargetWordsToSupabase()
                refreshCloudState()
            }
        }
    }

    LaunchedEffect(isAuthenticated) {
        dailyWordPicks = repository.getTodayWordPicks(supabaseService.currentUserId())
        refreshCloudState()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "LexiTrack",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )

        AuthCard(
            email = email,
            password = password,
            authMessage = authMessage,
            authInProgress = authInProgress,
            isAuthenticated = isAuthenticated,
            onEmailChange = { email = it.trim() },
            onPasswordChange = { password = it },
            onSignIn = {
                scope.launch {
                    authInProgress = true
                    authMessage = "Signing in..."
                    runCatching {
                        supabaseService.signIn(email = email.trim(), password = password)
                    }.onSuccess {
                        isAuthenticated = true
                        password = ""
                        authMessage = "Signed in"
                        refreshCloudState()
                    }.onFailure { error ->
                        authMessage = error.message ?: "Sign in failed"
                    }.also {
                        authInProgress = false
                    }
                }
            },
            onSignUp = {
                scope.launch {
                    authInProgress = true
                    authMessage = "Creating account..."
                    runCatching {
                        supabaseService.signUp(email = email.trim(), password = password)
                    }.onSuccess {
                        isAuthenticated = supabaseService.currentUserId() != null
                        if (isAuthenticated) {
                            password = ""
                        }
                        authMessage = if (isAuthenticated) {
                            "Account created"
                        } else {
                            "Check your email to confirm signup"
                        }
                        refreshCloudState()
                    }.onFailure { error ->
                        authMessage = error.message ?: "Signup failed"
                    }.also {
                        authInProgress = false
                    }
                }
            },
            onSignOut = {
                scope.launch {
                    authInProgress = true
                    supabaseService.signOut()
                    isAuthenticated = false
                    password = ""
                    authMessage = "Signed out"
                    authInProgress = false
                    refreshCloudState()
                }
            }
        )

        ProgressCard(
            progress = progress,
            cloudGoalAchieved = cloudGoalAchieved,
            cloudStreakDays = cloudStreakDays
        )

        DailyPicksCard(
            picks = dailyWordPicks,
            activeWords = progress.targetWords,
            onAddWord = { word ->
                repository.addTargetWord(word)
                refresh()
                syncTodayTargets()
            },
            onUseAll = {
                repository.addTargetWords(dailyWordPicks.map { it.word })
                refresh()
                syncTodayTargets()
            }
        )

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Today's target words",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = draftWord,
                        onValueChange = { draftWord = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        label = { Text("Add a word") }
                    )
                    Button(
                        onClick = {
                            repository.addTargetWord(draftWord)
                            draftWord = ""
                            refresh()
                            syncTodayTargets()
                        },
                        enabled = draftWord.isNotBlank()
                    ) {
                        Text("Add")
                    }
                }

                if (progress.targetWords.isEmpty()) {
                    Text(
                        text = "Add 5 words you want to use in real conversations today.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        progress.usage.forEach { usage ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${usage.word} (${usage.count})",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Button(
                                        onClick = {
                                            val matches = repository.recordTextUsage(usage.word, "Speech")
                                            refresh()
                                            if (matches.isNotEmpty()) {
                                                scope.launch {
                                                    repository.syncPendingUsageEvents()
                                                    repository.uploadToSupabase(matches, "Speech")
                                                    refreshCloudState()
                                                }
                                            }
                                        }
                                    ) {
                                        Text("I spoke this")
                                    }
                                    TextButton(
                                        onClick = {
                                            repository.removeTargetWord(usage.word)
                                            refresh()
                                            syncTodayTargets()
                                        }
                                    ) {
                                        Text("Remove")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Card {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Privacy controls",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Enable monitoring only after clear consent. LexiTrack stores matched words and timestamps, never full messages, passwords, or banking text.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(onClick = onOpenAccessibilitySettings) {
                        Text("Accessibility settings")
                    }
                    TextButton(
                        onClick = {
                            repository.clearTodayUsage()
                            refresh()
                        }
                    ) {
                        Text("Clear today")
                    }
                    TextButton(
                        onClick = {
                            repository.resetTodayForTesting()
                            draftWord = ""
                            refresh()
                            syncTodayTargets()
                        }
                    ) {
                        Text("Reset day")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DailyPicksCard(
    picks: List<DailyWordPick>,
    activeWords: List<String>,
    onAddWord: (String) -> Unit,
    onUseAll: () -> Unit
) {
    Card {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Daily bookish picks",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Uncommon words for sharper writing and conversation.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Button(
                    onClick = onUseAll,
                    enabled = picks.any { it.word !in activeWords }
                ) {
                    Text("Use all")
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                picks.forEach { pick ->
                    val alreadyActive = pick.word in activeWords
                    AssistChip(
                        onClick = { if (!alreadyActive) onAddWord(pick.word) },
                        label = {
                            Text("${pick.word} - L${pick.level}")
                        },
                        enabled = !alreadyActive
                    )
                }
            }

            picks.forEach { pick ->
                Text(
                    text = "${pick.word}: ${pick.meaning}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AuthCard(
    email: String,
    password: String,
    authMessage: String?,
    authInProgress: Boolean,
    isAuthenticated: Boolean,
    onEmailChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onSignIn: () -> Unit,
    onSignUp: () -> Unit,
    onSignOut: () -> Unit
) {
    var passwordVisible by remember { mutableStateOf(false) }
    val emailValid = email.isBlank() || isValidEmail(email)
    val canSubmit = isValidEmail(email) && password.length >= 6 && !authInProgress

    Card {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = if (isAuthenticated) "Supabase account connected" else "Supabase account",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )

            if (!isAuthenticated) {
                OutlinedTextField(
                    value = email,
                    onValueChange = onEmailChange,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Email") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    isError = !emailValid,
                    supportingText = {
                        if (!emailValid) {
                            Text("Enter a valid email address")
                        }
                    }
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = onPasswordChange,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Password") },
                    visualTransformation = if (passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        TextButton(onClick = { passwordVisible = !passwordVisible }) {
                            Text(if (passwordVisible) "Hide" else "Show")
                        }
                    },
                    supportingText = {
                        if (password.isNotEmpty() && password.length < 6) {
                            Text("Use at least 6 characters")
                        }
                    }
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onSignIn,
                        enabled = canSubmit
                    ) {
                        Text(if (authInProgress) "Working..." else "Sign in")
                    }
                    TextButton(
                        onClick = onSignUp,
                        enabled = canSubmit
                    ) {
                        Text("Sign up")
                    }
                }
            } else {
                Text(
                    text = "Cloud sync is active for target words, usage events, and streaks.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(
                    onClick = onSignOut,
                    enabled = !authInProgress
                ) {
                    Text(if (authInProgress) "Signing out..." else "Sign out")
                }
            }

            authMessage?.let { message ->
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun isValidEmail(email: String): Boolean =
    Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$").matches(email.trim())

@Composable
private fun ProgressCard(
    progress: DailyProgress,
    cloudGoalAchieved: Boolean?,
    cloudStreakDays: Int?
) {
    val targetTotal = progress.targetWords.size
    val goal = progress.goalCount
    val progressFraction = if (targetTotal == 0) 0f else progress.usedUniqueCount.toFloat() / targetTotal
    val combinedGoalAchieved = progress.goalAchieved || cloudGoalAchieved == true
    val streakDays = cloudStreakDays ?: progress.streakDays
    val goalStatus = when {
        combinedGoalAchieved -> "Goal achieved"
        cloudGoalAchieved == false -> "Goal in progress"
        else -> "Goal in progress"
    }
    val goalText = if (targetTotal == 0) {
        "Add target words to set today's goal"
    } else {
        "Goal: use at least $goal target words today"
    }

    Card {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Words used today: ${progress.usedUniqueCount}/$targetTotal",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
            LinearProgressIndicator(
                progress = { progressFraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = goalText,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = goalStatus,
                color = if (combinedGoalAchieved) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Streak: $streakDays days",
                style = MaterialTheme.typography.titleMedium
            )
        }
    }
}

@Composable
private fun LexiTrackTheme(content: @Composable () -> Unit) {
    MaterialTheme(content = content)
}
