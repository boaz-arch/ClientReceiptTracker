package com.company.supportvisit

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.text.InputType
import android.util.Log
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.company.supportvisit.auth.AuthSession
import com.company.supportvisit.databinding.ActivityTwoStepBinding
import com.company.supportvisit.graph.GraphException
import com.company.supportvisit.remote.ServerApi
import com.company.supportvisit.remote.TwoStepSetup
import com.company.supportvisit.remote.TwoStepStatus
import com.company.supportvisit.sync.SyncScheduler
import com.company.supportvisit.team.TeamRepository
import com.company.supportvisit.team.TeamSession
import com.company.supportvisit.ui.applySystemBarInsets
import com.company.supportvisit.ui.setUpBackBar
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * 2-step verification: after the emailed code, signing in also needs a 6-digit code from an
 * authenticator app (Microsoft Authenticator, Google Authenticator...) or a recovery code.
 * Turn it on or off, get new recovery codes, and (admins) require it for the whole company.
 */
class TwoStepActivity : AppCompatActivity() {

    private lateinit var binding: ActivityTwoStepBinding
    private var status: TwoStepStatus? = null
    private var setup: TwoStepSetup? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The key and recovery codes are shown here: keep them out of screenshots and the app switcher.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        binding = ActivityTwoStepBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarInsets()
        setUpBackBar(R.string.two_step_title)

        if (!AuthSession.isSignedIn) {
            Toast.makeText(this, R.string.two_step_sign_in_first, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        binding.tvRequiredBanner.isVisible = intent.getBooleanExtra(EXTRA_REQUIRED, false)

        binding.btnTurnOn.setOnClickListener { startSetup() }
        binding.btnGetApp.setOnClickListener { openStore() }
        binding.btnOpenAuthenticator.setOnClickListener { openAuthenticator() }
        binding.btnCopySecret.setOnClickListener { setup?.let { copy(it.secret, R.string.two_step_key_copied) } }
        binding.btnConfirm.setOnClickListener { confirm() }
        binding.btnCopyCodes.setOnClickListener { copy(binding.tvRecoveryCodes.text.toString(), R.string.two_step_codes_copied) }
        binding.btnShareCodes.setOnClickListener { shareCodes() }
        binding.btnSavedCodes.setOnClickListener { load() }
        binding.btnNewRecoveryCodes.setOnClickListener { askForCode(R.string.two_step_new_codes) { code -> newRecoveryCodes(code) } }
        binding.btnTurnOff.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.two_step_turn_off)
                .setMessage(R.string.two_step_turn_off_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.two_step_turn_off) { _, _ -> askForCode(R.string.two_step_turn_off) { code -> turnOff(code) } }
                .show()
        }
        binding.switchRequire.setOnCheckedChangeListener { view, checked ->
            if (!view.isPressed) return@setOnCheckedChangeListener
            setCompanyRule(checked)
        }
        load()
    }

    private fun load() {
        setup = null
        busy(onError = { binding.tvError.isVisible = true }) { api ->
            val s = withContext(Dispatchers.IO) { api.twoStepStatus() }
            status = s
            TeamRepository.refresh(this)
            showStatus(s)
        }
    }

    private fun showStatus(s: TwoStepStatus) {
        binding.tvError.isVisible = false
        binding.tvStatus.setText(if (s.enabled) R.string.two_step_is_on else R.string.two_step_is_off)
        binding.tvIntro.isVisible = true
        binding.btnTurnOn.isVisible = !s.enabled
        binding.groupSetup.isVisible = false
        binding.groupRecovery.isVisible = false
        binding.groupOn.isVisible = s.enabled
        binding.tvRecoveryLeft.text = resources.getQuantityString(R.plurals.two_step_codes_left, s.recoveryCodesLeft, s.recoveryCodesLeft)
        binding.btnTurnOff.isVisible = !s.requiredByCompany
        binding.tvRequiredNote.isVisible = s.requiredByCompany
        binding.tvRequiredBanner.isVisible = s.requiredByCompany && !s.enabled

        val admin = TeamSession.isTeamMember(this) && TeamSession.role(this).canManageCompany
        binding.groupAdmin.isVisible = admin
        binding.switchRequire.isChecked = TeamSession.twoStepRequired(this)
    }

    // region Turning it on

    private fun startSetup() = busy { api ->
        val s = withContext(Dispatchers.IO) { api.startTwoStepSetup() }
        setup = s
        binding.tvSecret.text = s.secret.chunked(4).joinToString(" ")
        binding.ivQr.setImageBitmap(qrCode(s.uri, 600))
        binding.btnTurnOn.isVisible = false
        binding.tvIntro.isVisible = false
        binding.groupSetup.isVisible = true
        binding.etCode.text = null
    }

    private fun confirm() {
        val code = binding.etCode.text.toString().trim()
        if (code.length != 6) {
            binding.etCode.error = getString(R.string.sign_in_code_invalid)
            return
        }
        busy { api ->
            val codes = withContext(Dispatchers.IO) { api.enableTwoStep(code) }
            setup = null
            TeamRepository.refresh(this)
            // Visits held back because the company requires 2-step verification go out now.
            app.visitRepository.retryAllFailed()
            SyncScheduler.enqueue(this)
            showRecoveryCodes(codes)
            Toast.makeText(this, R.string.two_step_turned_on, Toast.LENGTH_LONG).show()
        }
    }

    private fun showRecoveryCodes(codes: List<String>) {
        binding.tvStatus.setText(R.string.two_step_is_on)
        binding.tvIntro.isVisible = false
        binding.tvRequiredBanner.isVisible = false
        binding.btnTurnOn.isVisible = false
        binding.groupSetup.isVisible = false
        binding.groupOn.isVisible = false
        binding.groupAdmin.isVisible = false
        binding.groupRecovery.isVisible = true
        binding.tvRecoveryCodes.text = codes.joinToString("\n")
    }

    /** Microsoft Authenticator in Google Play. */
    private fun openStore() {
        val market = Intent(Intent.ACTION_VIEW, "market://details?id=$MICROSOFT_AUTHENTICATOR".toUri())
        val web = Intent(Intent.ACTION_VIEW, "https://play.google.com/store/apps/details?id=$MICROSOFT_AUTHENTICATOR".toUri())
        try {
            startActivity(market)
        } catch (e: ActivityNotFoundException) {
            runCatching { startActivity(web) }
        }
    }

    /** Hands the otpauth:// link to an authenticator app on this phone, if one takes it. */
    private fun openAuthenticator() {
        val uri = setup?.uri ?: return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri.toUri()))
        } catch (e: ActivityNotFoundException) {
            AlertDialog.Builder(this)
                .setMessage(R.string.two_step_no_app_opened)
                .setPositiveButton(R.string.ok, null)
                .show()
        }
    }

    // endregion

    // region On: new recovery codes, turning it off

    private fun newRecoveryCodes(code: String) = busy { api ->
        val codes = withContext(Dispatchers.IO) { api.newRecoveryCodes(code) }
        showRecoveryCodes(codes)
    }

    private fun turnOff(code: String) = busy { api ->
        withContext(Dispatchers.IO) { api.disableTwoStep(code) }
        Toast.makeText(this, R.string.two_step_turned_off, Toast.LENGTH_LONG).show()
        load()
    }

    private fun askForCode(@StringRes title: Int, onCode: (String) -> Unit) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setHint(R.string.two_step_code_or_recovery)
            textDirection = android.view.View.TEXT_DIRECTION_LTR
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container = FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(R.string.two_step_enter_code)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ok) { _, _ ->
                val code = input.text.toString().trim()
                if (code.isNotEmpty()) onCode(code)
            }
            .show()
    }

    // endregion

    /** Admin: everyone in the company must use 2-step verification. */
    private fun setCompanyRule(required: Boolean) {
        binding.switchRequire.isEnabled = false
        lifecycleScope.launch {
            val result = runCatching {
                val api = TeamRepository.api(this@TwoStepActivity) ?: error("No server")
                withContext(Dispatchers.IO) { api.setCompanyRequiresTwoStep(required) }
            }
            binding.switchRequire.isEnabled = true
            result.onSuccess {
                TeamRepository.refresh(this@TwoStepActivity)
                Toast.makeText(
                    this@TwoStepActivity,
                    if (required) R.string.two_step_required_on else R.string.two_step_required_off,
                    Toast.LENGTH_LONG
                ).show()
            }.onFailure { e ->
                binding.switchRequire.isChecked = !required
                val message = if ((e as? GraphException)?.errorCode == "enable_two_step_first") {
                    R.string.two_step_enable_yourself_first
                } else {
                    messageFor(e)
                }
                Toast.makeText(this@TwoStepActivity, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun copy(text: String, @StringRes done: Int) {
        val clip = ClipData.newPlainText(getString(R.string.two_step_title), text.replace(" ", "").ifBlank { return })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
        Toast.makeText(this, done, Toast.LENGTH_SHORT).show()
    }

    private fun shareCodes() {
        val text = getString(R.string.two_step_codes_share_text, AuthSession.accountEmail.value.orEmpty()) +
            "\n\n" + binding.tvRecoveryCodes.text
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
    }

    private fun busy(onError: (Exception) -> Unit = {}, block: suspend (ServerApi) -> Unit) {
        binding.progress.isVisible = true
        listOf(binding.btnTurnOn, binding.btnConfirm, binding.btnNewRecoveryCodes, binding.btnTurnOff).forEach { it.isEnabled = false }
        lifecycleScope.launch {
            try {
                val api = TeamRepository.api(this@TwoStepActivity) ?: throw IllegalStateException("No server")
                block(api)
            } catch (e: Exception) {
                Log.w(TAG, "2-step step failed: ${e.javaClass.simpleName}")
                onError(e)
                Toast.makeText(this@TwoStepActivity, messageFor(e), Toast.LENGTH_LONG).show()
            } finally {
                binding.progress.isVisible = false
                listOf(binding.btnTurnOn, binding.btnConfirm, binding.btnNewRecoveryCodes, binding.btnTurnOff).forEach { it.isEnabled = true }
            }
        }
    }

    private fun messageFor(e: Throwable): Int = when {
        e is GraphException && e.errorCode == "invalid_code" -> R.string.two_step_wrong_code
        e is GraphException && e.errorCode == "required_by_company" -> R.string.two_step_required_note
        e is GraphException && e.code == 429 -> R.string.sign_in_wait
        e is GraphException && e.code == 401 -> R.string.sync_error_sign_in
        e is IOException -> R.string.action_failed_offline
        else -> R.string.two_step_failed
    }

    companion object {
        private const val TAG = "TwoStep"
        private const val EXTRA_REQUIRED = "required"
        private const val MICROSOFT_AUTHENTICATOR = "com.azure.authenticator"

        fun intent(context: Context, required: Boolean = false) =
            Intent(context, TwoStepActivity::class.java).putExtra(EXTRA_REQUIRED, required)

        /** A QR code as a black-on-white bitmap. */
        fun qrCode(text: String, size: Int): Bitmap {
            val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
            val pixels = IntArray(size * size) { i -> if (matrix[i % size, i / size]) Color.BLACK else Color.WHITE }
            return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
        }
    }
}
