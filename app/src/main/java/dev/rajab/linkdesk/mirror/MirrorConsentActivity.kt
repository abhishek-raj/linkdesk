package dev.rajab.linkdesk.mirror

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import dev.rajab.linkdesk.LinkDeskApplication

/**
 * Shows Android's prompt to capture the phone's screen, on the phone, over whatever is there,
 * and hands the answer to [PhoneMirror]. Each answer is good for one mirroring session.
 */
class MirrorConsentActivity : ComponentActivity() {
    private val mirror get() = (application as LinkDeskApplication).container.phoneMirror
    private val request get() = intent.getIntExtra(EXTRA_REQUEST, -1)

    private val ask = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        mirror.onConsentResult(request, result.resultCode, result.data)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mirror.onConsentShown(request)
        if (savedInstanceState != null) return
        val manager = getSystemService(MediaProjectionManager::class.java)
        // The whole screen, not one app: the monitor mirrors the phone.
        val prompt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            manager.createScreenCaptureIntent()
        }
        try {
            ask.launch(prompt)
        } catch (e: ActivityNotFoundException) {
            mirror.onConsentResult(request, Activity.RESULT_CANCELED, null)
            finish()
        }
    }

    companion object {
        private const val EXTRA_REQUEST = "request"

        fun intent(context: Context, request: Int): Intent =
            Intent(context, MirrorConsentActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_REQUEST, request)
    }
}
