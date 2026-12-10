package com.company.supportvisit.ui

import android.app.Activity
import com.company.supportvisit.team.TeamSession
import com.company.supportvisit.TwoStepActivity
import com.company.supportvisit.SignInActivity
import com.company.supportvisit.auth.AuthSession

object SignInHelper {

    /**
     * True when signed in. Otherwise opens the sign-in screen and returns false: the user
     * repeats the action once signed in.
     */
    fun ensureSignedIn(activity: Activity): Boolean {
        if (!AuthSession.isSignedIn) {
            activity.startActivity(SignInActivity.intent(activity))
            return false
        }
        // Signed in, but the company requires 2-step verification first.
        if (TeamSession.twoStepSetupNeeded(activity)) {
            activity.startActivity(TwoStepActivity.intent(activity, required = true))
            return false
        }
        return true
    }
}
