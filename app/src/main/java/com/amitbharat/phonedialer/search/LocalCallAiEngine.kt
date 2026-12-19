package com.amitbharat.phonedialer.search

import android.content.Context
import org.json.JSONObject
import java.util.Calendar

/**
 * 100% On-Device Call AI Engine.
 * Evaluates unknown numbers using local pattern heuristics + on-device usage history
 * (no third-party APIs or caller-ID uploads) and generates context-aware quick SMS replies.
 */
object LocalCallAiEngine {

    private const val PREFS_NAME = "dialer_local_ai"
    private const val KEY_NUMBER_SCORES = "number_scores"

    enum class RiskLevel {
        SAFE,
        TELEMARKETER,
        SUSPICIOUS
    }

    data class CallRiskAssessment(
        val level: RiskLevel,
        val label: String,
        val reason: String
    )

    fun recordCallOutcome(context: Context, rawNumber: String?, blockedOrSpam: Boolean) {
        val digits = rawNumber.orEmpty().filter { it.isDigit() }.takeLast(10)
        if (digits.length < 5) return
        val appCtx = context.applicationContext
        Thread {
            try {
                val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val obj = JSONObject(prefs.getString(KEY_NUMBER_SCORES, "{}") ?: "{}")
                val delta = if (blockedOrSpam) -2 else 1
                obj.put(digits, (obj.optInt(digits, 0) + delta).coerceIn(-10, 10))
                prefs.edit().putString(KEY_NUMBER_SCORES, obj.toString()).apply()
            } catch (_: Exception) {
            }
        }.start()
    }

    fun assessNumberWithHistory(context: Context, rawNumber: String?, isSavedContact: Boolean): CallRiskAssessment {
        val base = assessNumber(rawNumber, isSavedContact)
        if (isSavedContact) return base
        val digits = rawNumber.orEmpty().filter { it.isDigit() }.takeLast(10)
        if (digits.length >= 5) {
            try {
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val obj = JSONObject(prefs.getString(KEY_NUMBER_SCORES, "{}") ?: "{}")
                val score = obj.optInt(digits, 0)
                if (score <= -2) {
                    return CallRiskAssessment(RiskLevel.SUSPICIOUS, "Flagged Locally", "Previously blocked or marked spam on this device")
                } else if (score >= 2) {
                    return CallRiskAssessment(RiskLevel.SAFE, "Frequent Caller", "Learned as trusted from your local call history")
                }
            } catch (_: Exception) {
            }
        }
        return base
    }

    fun assessNumber(rawNumber: String?, isSavedContact: Boolean): CallRiskAssessment {
        if (isSavedContact) {
            return CallRiskAssessment(RiskLevel.SAFE, "Saved Contact", "Verified in your local contacts")
        }
        val digits = rawNumber.orEmpty().filter { it.isDigit() }
        if (digits.isEmpty()) {
            return CallRiskAssessment(RiskLevel.SUSPICIOUS, "Private / Hidden", "No caller number provided")
        }
        // Indian 140 / 160 telemarketing prefixes or short commercial codes
        if (digits.startsWith("140") || digits.startsWith("160") || (digits.length in 5..6)) {
            return CallRiskAssessment(
                RiskLevel.TELEMARKETER,
                "Likely Telemarketer",
                "Commercial / service prefix detected locally"
            )
        }
        // Repeated-digit or sequential synthetic spam patterns
        val distinctDigits = digits.takeLast(8).toSet().size
        if (digits.length >= 8 && distinctDigits <= 2) {
            return CallRiskAssessment(
                RiskLevel.SUSPICIOUS,
                "Suspicious Pattern",
                "Low digit entropy detected on-device"
            )
        }
        return CallRiskAssessment(RiskLevel.SAFE, "Unknown Number", "No local spam pattern detected")
    }

    fun getSmartQuickReplies(): List<String> {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val greeting = when (hour) {
            in 5..11 -> "Good morning,"
            in 12..16 -> "Good afternoon,"
            else -> "Good evening,"
        }
        return listOf(
            "$greeting I'm in a meeting. Will call you back shortly.",
            "Can't talk right now. Please send a message or WhatsApp.",
            "On my way—will reach out in 10 minutes."
        )
    }
}
