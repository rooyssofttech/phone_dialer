package com.amitbharat.phonedialer.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.amitbharat.phonedialer.telecom.CallManager
import com.amitbharat.phonedialer.telecom.DialerInCallService

class CallNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            DialerInCallService.ACTION_HANGUP -> {
                CallManager.disconnectCall()
            }
            DialerInCallService.ACTION_REJECT -> {
                CallManager.rejectCall()
            }
            DialerInCallService.ACTION_ANSWER -> {
                CallManager.answerCall()
                val activityIntent = Intent(context, com.amitbharat.phonedialer.ui.incall.InCallActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                try {
                    context.startActivity(activityIntent)
                } catch (_: Exception) {
                }
            }
            DialerInCallService.ACTION_SPEAKER -> {
                val current = CallManager.callState.value.isSpeakerOn
                CallManager.setSpeakerphoneOn(!current)
            }
            DialerInCallService.ACTION_MUTE -> {
                val current = CallManager.callState.value.isMuted
                CallManager.setMuted(!current)
            }
        }
    }
}
