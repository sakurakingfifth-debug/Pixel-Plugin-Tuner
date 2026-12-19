package com.panl.hook.pixel.plugin.tuner

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity

/**
 * Invisible trampoline used only by the two launcher activity-aliases.
 *
 * Switching an alias while an activity launched through that same alias is on
 * screen makes ActivityTaskManager close its task. Starting the real MainActivity
 * as an explicit task means the launcher alias can be flipped at runtime for
 * theme changes without ever dismissing the app the user is looking at.
 */
class LauncherEntry : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        finish()
        overridePendingTransition(0, 0)
    }
}
