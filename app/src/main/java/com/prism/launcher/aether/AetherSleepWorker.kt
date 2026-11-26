package com.prism.launcher.aether

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import com.prism.launcher.aether.AetherIpcProtocol as Ipc

/**
 * Phase 11: Aether sleeps while the phone does.
 *
 * Once a day, when the phone is idle and charging, this asks [AetherService] -- in the `:aether` process, where her
 * brain lives -- for a night ([AetherStudio.sleepNight]): her own clock and REM switch stage it, spindle-coupled replay
 * consolidates the day's memories into her neocortex, the slow waves renormalise the day's learning, REM eases her fear
 * memories, and the brain is saved. A real offline consolidation phase, run when it costs the person nothing.
 *
 * It binds rather than starting the service: a bound service needs no foreground notification and may be started from
 * the background, and the night is minutes long. The worker waits for the service's answer (or gives up after
 * [WAIT_MINUTES], leaving the night to finish on its own).
 */
class AetherSleepWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (!AetherTuning.sleep) return Result.success()
        if (!AetherStudio.hasTrainedWeights()) return Result.success()
        val answer = CompletableDeferred<Pair<Boolean, String>>()
        val replies = Messenger(Handler(Looper.getMainLooper()) { msg ->
            if (msg.what == Ipc.MSG_SLEEP_DONE) {
                answer.complete(msg.data.getBoolean(Ipc.KEY_SLEEP_OK) to msg.data.getString(Ipc.KEY_SUMMARY, ""))
            }
            true
        })
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                try {
                    Messenger(service).send(Message.obtain(null, Ipc.MSG_SLEEP).apply { replyTo = replies })
                } catch (e: RemoteException) {
                    answer.complete(false to "The Aether service went away.")
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (!answer.isCompleted) answer.complete(false to "The Aether service went away.")
            }
        }
        val bound = ctx.bindService(Intent(ctx, AetherService::class.java), connection, Context.BIND_AUTO_CREATE)
        if (!bound) return Result.failure()
        return try {
            val (ok, summary) = withTimeoutOrNull(TimeUnit.MINUTES.toMillis(WAIT_MINUTES)) { answer.await() }
                ?: (true to "Her night is still running; it will finish and save on its own.")
            AetherLog.info(AetherLog.Area.SERVICE, "Idle sleep: $summary")
            // A periodic job runs again tomorrow either way; failure just records that tonight's night did not happen.
            if (ok || summary.startsWith("No trained") || summary.contains("built before")) Result.success() else Result.failure()
        } finally {
            try { ctx.unbindService(connection) } catch (_: IllegalArgumentException) { }
        }
    }

    companion object {
        private const val WORK_NAME = "AetherIdleSleep"
        private const val WAIT_MINUTES = 9L

        /** (Re)schedules the nightly sleep: once a day, only while the phone is idle and charging. */
        fun schedule(context: Context) {
            if (!AetherTuning.sleep) {
                WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiresCharging(true)
                .setRequiresDeviceIdle(true)
                .setRequiresBatteryNotLow(true)
                .build()
            // No backoff: WorkManager rejects backoff criteria on an idle-mode job (the OS reschedules idle jobs
            // itself), and a failed night simply waits for the next idle, charging window.
            val request = PeriodicWorkRequestBuilder<AetherSleepWorker>(24, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            // Scheduling runs in Application.onCreate: it must never take the app down with it.
            try {
                WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
            } catch (e: IllegalArgumentException) {
                AetherLog.info(AetherLog.Area.SERVICE, "Idle sleep not scheduled: ${e.message}")
            } catch (e: IllegalStateException) {
                AetherLog.info(AetherLog.Area.SERVICE, "Idle sleep not scheduled: ${e.message}")
            }
        }
    }
}
