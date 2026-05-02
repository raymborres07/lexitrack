package com.lexitrack

import android.accessibilityservice.AccessibilityService
import android.text.InputType
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MyAccessibilityService : AccessibilityService() {
    private val repository by lazy { DailyWordRepository(this) }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeFieldId: String? = null
    private var activeFieldText: String = ""

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (repository.ensureCurrentDate()) {
            clearActiveField()
        }

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> handleFocusedNode(event.source)
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> handleTextChanged(event)
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> flushActiveField()
        }
    }

    override fun onInterrupt() {
        flushActiveField()
    }

    override fun onDestroy() {
        flushActiveField()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun handleFocusedNode(node: AccessibilityNodeInfo?) {
        if (node == null) return
        if (node.isSensitiveInput()) {
            clearActiveField()
            return
        }

        val fieldId = node.stableFieldId()
        if (fieldId != activeFieldId) {
            flushActiveField()
            activeFieldId = fieldId
            activeFieldText = safeTextFromNode(node)
        }
    }

    private fun handleTextChanged(event: AccessibilityEvent) {
        val node = event.source
        if (node != null && node.isSensitiveInput()) {
            clearActiveField()
            return
        }

        val fieldId = node?.stableFieldId() ?: "${event.packageName}:${event.className}"
        if (fieldId != activeFieldId) {
            flushActiveField()
            activeFieldId = fieldId
        }

        val currentText = safeTextFromNode(node).ifBlank {
            event.text.joinToString(separator = " ")
        }

        if (currentText.isNotBlank()) {
            activeFieldText = currentText
        }
    }

    private fun flushActiveField() {
        val textToCheck = activeFieldText.trim()
        if (textToCheck.isNotBlank()) {
            // DailyWordRepository filters this text down to today's target words only.
            val matches = repository.recordTextUsage(textToCheck)
            if (matches.isNotEmpty()) {
                serviceScope.launch {
                    repository.syncPendingUsageEvents()
                    repository.uploadToSupabase(matches)
                }
            }
        }
        clearActiveField()
    }

    private fun safeTextFromNode(node: AccessibilityNodeInfo?): String {
        if (node == null || node.isSensitiveInput()) return ""
        return node.text?.toString().orEmpty()
    }

    private fun clearActiveField() {
        activeFieldId = null
        activeFieldText = ""
    }

    private fun AccessibilityNodeInfo.stableFieldId(): String {
        val viewId = viewIdResourceName ?: ""
        val className = className?.toString().orEmpty()
        val packageName = packageName?.toString().orEmpty()
        return "$packageName:$className:$viewId:${hashCode()}"
    }

    private fun AccessibilityNodeInfo.isSensitiveInput(): Boolean {
        if (isPassword) return true

        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val isTextPassword = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        val isNumberPassword = variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        if (isTextPassword || isNumberPassword) return true

        val idAndClass = "${viewIdResourceName.orEmpty()} ${className?.toString().orEmpty()}".lowercase()
        return SENSITIVE_FIELD_HINTS.any { hint -> idAndClass.contains(hint) }
    }

    companion object {
        private val SENSITIVE_FIELD_HINTS = listOf(
            "password",
            "passcode",
            "pin",
            "otp",
            "cvv",
            "cvc",
            "credit",
            "card",
            "security"
        )
    }
}
