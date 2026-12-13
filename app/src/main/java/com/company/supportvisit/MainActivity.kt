package com.company.supportvisit

import android.content.Intent
import android.Manifest
import com.company.supportvisit.plans.Feature
import com.company.supportvisit.plans.PlanManager
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.company.supportvisit.account.AccountDeletion
import com.company.supportvisit.dashboard.DashboardViewModel
import com.company.supportvisit.databinding.ActivityMainBinding
import com.company.supportvisit.notifications.Notifier
import com.company.supportvisit.auth.AuthSession
import com.company.supportvisit.team.TeamSession
import com.company.supportvisit.ui.applySystemBarInsets
import com.company.supportvisit.utils.DateUtils
import com.company.supportvisit.utils.Money
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Home: greeting, the main actions (new visit, visit reports, clients) and this month at a glance.
 * Charts and filters live in [InsightsActivity] so this screen stays calm.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    /** Default filter = this month, everyone: exactly the "This month" card. */
    private val viewModel: DashboardViewModel by viewModels()

    private var deletionPromptShown = false

    private var companySetupShown = false

    private var twoStepShown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.applySystemBarInsets()
        setUpPressBackTwiceToExit()
        askForNotificationsOnce()

        binding.tvToday.text = LocalDate.now().format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL))

        binding.btnNewVisit.setOnClickListener { startActivity(Intent(this, NewVisitActivity::class.java)) }
        binding.btnSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        binding.btnPastVisits.setOnClickListener { startActivity(PastVisitsActivity.intent(this)) }
        binding.tvUnsent.setOnClickListener { startActivity(PastVisitsActivity.intent(this)) }
        binding.tvDraft.setOnClickListener { startActivity(Intent(this, NewVisitActivity::class.java)) }
        binding.btnClients.setOnClickListener { startActivity(Intent(this, ClientsActivity::class.java)) }
        binding.btnReceipts.setOnClickListener { startActivity(ReceiptsActivity.intent(this)) }
        binding.btnMonthlyReports.setOnClickListener {
            PlanManager.runIfAllowed(this, Feature.BILLING) { startActivity(Intent(this, MonthlyReportActivity::class.java)) }
        }
        val openInsights = {
            PlanManager.runIfAllowed(this, Feature.INSIGHTS) { startActivity(Intent(this, InsightsActivity::class.java)) }
        }
        binding.btnInsights.setOnClickListener { openInsights() }
        binding.cardMonth.setOnClickListener { openInsights() }
        binding.btnTasks.setOnClickListener { startActivity(Intent(this, TasksActivity::class.java)) }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    if (AuthSession.refreshAccount() != null) checkPendingDeletion()
                    AuthSession.accountEmail.collect { email ->
                        binding.tvUser.text = if (email.isNullOrBlank()) {
                            getString(R.string.greeting_guest)
                        } else {
                            getString(R.string.greeting_name, email.substringBefore("@"))
                        }
                    }
                }
                launch {
                    val me = TeamSession.userId(this@MainActivity)
                    app.taskRepository.observeTasks().collect { tasks ->
                        val open = tasks.count { !it.done && (me.isBlank() || it.assigneeId == me || (it.assigneeId == null && it.createdById == me)) }
                        binding.btnTasks.text = if (open == 0) getString(R.string.home_tasks)
                        else getString(R.string.home_tasks) + " · " + resources.getQuantityString(R.plurals.home_tasks_open, open, open)
                    }
                }
                launch {
                    viewModel.data.collect { d ->
                        if (d == null) return@collect
                        binding.tvKpiVisits.text = d.visitCount.toString()
                        binding.tvKpiHours.text = Money.hours(d.hours)
                        binding.colKpiAmount.isVisible = d.amount != null
                        d.amount?.let { binding.tvKpiAmount.text = Money.format(this@MainActivity, it) }
                        binding.tvUnsent.isVisible = d.unsentCount > 0
                        binding.tvUnsent.text = resources.getQuantityString(R.plurals.unsent_banner, d.unsentCount, d.unsentCount)
                    }
                }
            }
        }
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* the app works either way */ }

    /** Android 13+: ask once whether we may notify about failed sends and assigned tasks. */
    private fun askForNotificationsOnce() {
        if (!Notifier.needsPermission(this)) return
        val prefs = getSharedPreferences(PREFS_UI, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_ASKED_NOTIFICATIONS, false)) return
        prefs.edit().putBoolean(KEY_ASKED_NOTIFICATIONS, true).apply()
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /** Back on the home screen asks for a second press within 2 seconds before leaving the app. */
    private fun setUpPressBackTwiceToExit() {
        var lastBackAt = 0L
        var hint: Toast? = null
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val now = SystemClock.elapsedRealtime()
                if (now - lastBackAt < EXIT_WINDOW_MS) {
                    hint?.cancel()
                    finish()
                } else {
                    lastBackAt = now
                    hint = Toast.makeText(this@MainActivity, R.string.press_back_again_to_exit, Toast.LENGTH_SHORT)
                        .also { it.show() }
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        viewModel.refresh()
        maybeAskForCompanySetup()
        maybeAskForTwoStep()
        showUnfinishedVisit()
        showRunningTimer()
    }

    /** "Timer running on <task> since 10:15": tap to open the task and finish it. */
    private fun showRunningTimer() {
        lifecycleScope.launch {
            val running = app.taskRepository.runningTimer(TeamSession.userId(this@MainActivity).ifBlank { null })
            binding.tvTimer.isVisible = running != null
            val (task, entry) = running ?: return@launch
            val since = Instant.ofEpochMilli(entry.start).atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("HH:mm", java.util.Locale.US))
            binding.tvTimer.text = getString(R.string.timer_running_on, task.title, since)
            binding.tvTimer.setOnClickListener { startActivity(TaskEditActivity.intent(this@MainActivity, task.id)) }
        }
    }

    /** "Visit in progress since 10:15": a New Visit form that was started and not sent yet. */
    private fun showUnfinishedVisit() {
        lifecycleScope.launch {
            val draft = app.visitRepository.getDraft()
            binding.tvDraft.isVisible = draft != null
            if (draft == null) return@launch
            binding.tvDraft.text = if (draft.startTime.isNotBlank() && draft.endTime.isBlank()) {
                getString(R.string.draft_in_progress, draft.startTime)
            } else {
                getString(R.string.draft_unfinished)
            }
        }
    }

    /** The first admin of a new company sets up its name and logo before the team starts reporting. */
    /** The company requires 2-step verification: set it up now (nothing syncs until then). */
    private fun maybeAskForTwoStep() {
        if (twoStepShown || !TeamSession.twoStepSetupNeeded(this)) return
        twoStepShown = true
        startActivity(TwoStepActivity.intent(this, required = true))
    }

    private fun maybeAskForCompanySetup() {
        if (companySetupShown) return
        if (!TeamSession.isTeamMember(this) || !TeamSession.role(this).canManageCompany) return
        if (TeamSession.company(this).isConfigured) return
        companySetupShown = true
        startActivity(Intent(this, CompanySetupActivity::class.java))
    }


    /** If this account is scheduled for deletion, offer to restore it (within the 14 days). */
    private suspend fun checkPendingDeletion() {
        if (deletionPromptShown) return
        val status = try {
            AccountDeletion.status(this)
        } catch (e: Exception) {
            null // offline or not set up: ask next time
        } ?: return
        if (!status.pending) return
        deletionPromptShown = true
        val date = status.purgeAt?.let {
            DateUtils.formatForDisplay(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate().toString())
        }.orEmpty()
        AlertDialog.Builder(this)
            .setTitle(R.string.restore_account_title)
            .setMessage(getString(R.string.restore_account_message, date))
            .setCancelable(false)
            .setPositiveButton(R.string.restore_account) { _, _ ->
                lifecycleScope.launch {
                    try {
                        AccountDeletion.restore(this@MainActivity)
                        Toast.makeText(this@MainActivity, R.string.restore_account_done, Toast.LENGTH_LONG).show()
                    } catch (e: Exception) {
                        Toast.makeText(this@MainActivity, R.string.action_failed_offline, Toast.LENGTH_LONG).show()
                        deletionPromptShown = false
                    }
                }
            }
            .setNegativeButton(R.string.restore_account_keep_deleting) { _, _ ->
                lifecycleScope.launch {
                    AccountDeletion.wipeLocalData(this@MainActivity)
                    runCatching { AuthSession.signOut() }
                }
            }
            .show()
    }

    private companion object {
        const val EXIT_WINDOW_MS = 2_000L
        const val PREFS_UI = "home_ui"
        const val KEY_ASKED_NOTIFICATIONS = "asked_notifications"
    }
}
