package com.amitbharat.phonedialer.search

import java.util.Calendar

/**
 * 100% On-Device Call AI Engine.
 * Evaluates unknown numbers using local pattern heuristics (no third-party APIs or caller-ID uploads)
 * and generates context-aware quick SMS replies.
 */
object LocalCallAiEngine {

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
