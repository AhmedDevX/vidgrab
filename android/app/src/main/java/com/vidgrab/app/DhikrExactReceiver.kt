package com.vidgrab.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The system saying that the exact-alarm access was granted or taken away.
 *
 * Without this the app only learned about a change at its next arm, so a revocation in the middle of the day showed up
 * as reminders that quietly drifted later, with nothing in the log explaining it. Now the change re-arms at once and
 * says so in the log.
 */
class DhikrExactReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val allowed = DhikrReminder.exactAllowed(context)
        DhikrReminder.log(context, if (allowed)
            "exact-alarm access granted: re-arming now"
        else "exact-alarm access revoked: re-arming as an inexact alarm")
        DhikrReminder.scheduleNext(context)
    }
}
