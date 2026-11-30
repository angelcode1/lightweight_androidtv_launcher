package com.tvlauncher

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import java.util.UUID

class WallpaperRefreshJobService : JobService() {
    private var running: JobParameters? = null
    private var cancelRefresh: (() -> Unit)? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val extras = params.extras
        val command = extras.getString(EXTRA_COMMAND, ControlReceiver.ACTION_WALLPAPER_REFRESH)
        val requestId = extras.getString(ControlReceiver.EXTRA_REQUEST_ID, "")
        val replyPackage = extras.getString(ControlReceiver.EXTRA_REPLY_PACKAGE, "")

        val revision = extras.getString(EXTRA_REVISION)
        if (command == ControlReceiver.ACTION_WALLPAPER_SET_SOURCE &&
            revision != NatureWallpaperManager.sourceRevision(this)
        ) {
            sendFinalResult(requestId, replyPackage, command, false, "superseded")
            return false
        }

        running = params
        cancelRefresh = NatureWallpaperManager.refreshAsync(
            applicationContext,
            force = true
        ) { result ->
            if (running !== params) return@refreshAsync
            running = null
            cancelRefresh = null
            val success = result == NatureWallpaperManager.RefreshResult.SUCCESS
            if (success) {
                notifyWallpaperChanged()
            }

            val message = when (result) {
                NatureWallpaperManager.RefreshResult.SUCCESS ->
                    if (command == ControlReceiver.ACTION_WALLPAPER_SET_SOURCE) {
                        "wallpaper_source_set"
                    } else {
                        "wallpaper_refreshed"
                    }
                NatureWallpaperManager.RefreshResult.BUSY -> "already_in_progress"
                NatureWallpaperManager.RefreshResult.STALE -> "superseded"
                NatureWallpaperManager.RefreshResult.FAILED ->
                    if (command == ControlReceiver.ACTION_WALLPAPER_SET_SOURCE) {
                        "wallpaper_source_fetch_failed"
                    } else {
                        "wallpaper_refresh_failed"
                    }
            }

            sendFinalResult(
                requestId = requestId,
                replyPackage = replyPackage,
                command = command,
                success = success,
                message = message
            )
            jobFinished(params, false)
        }

        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running = null
        cancelRefresh?.invoke()
        cancelRefresh = null
        return true
    }

    private fun notifyWallpaperChanged() {
        sendBroadcast(
            Intent(ControlReceiver.ACTION_WALLPAPER_CHANGED).setPackage(packageName)
        )
    }

    private fun sendFinalResult(
        requestId: String,
        replyPackage: String,
        command: String,
        success: Boolean,
        message: String
    ) {
        if (replyPackage.isEmpty()) return

        val reply = Intent(ControlReceiver.ACTION_RESULT)
            .setPackage(replyPackage)
            .putExtra(ControlReceiver.EXTRA_REQUEST_ID, requestId)
            .putExtra(ControlReceiver.EXTRA_COMMAND, command)
            .putExtra(ControlReceiver.EXTRA_SUCCESS, success)
            .putExtra(ControlReceiver.EXTRA_MESSAGE, message)

        sendBroadcast(reply, ControlReceiver.CONTROL_PERMISSION)
    }

    companion object {
        private const val JOB_ID = 0x475A11
        private const val EXTRA_COMMAND = "job_command"

        private const val EXTRA_REVISION = "source_revision"

        enum class ScheduleResult {
            ACCEPTED,
            BUSY,
            FAILED
        }

        fun schedule(
            context: Context,
            command: String,
            requestId: String,
            replyPackage: String,
            source: String? = null,
            customUrl: String? = null
        ): ScheduleResult {
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE)
                as? JobScheduler ?: return ScheduleResult.FAILED

            if (scheduler.allPendingJobs.any { it.id == JOB_ID }) return ScheduleResult.BUSY

            val revision = UUID.randomUUID().toString()
            val extras = PersistableBundle().apply {
                putString(EXTRA_COMMAND, command)
                putString(ControlReceiver.EXTRA_REQUEST_ID, requestId)
                putString(ControlReceiver.EXTRA_REPLY_PACKAGE, replyPackage)
                if (source != null) putString(EXTRA_REVISION, revision)
            }

            return try {
                val job = JobInfo.Builder(
                    JOB_ID,
                    ComponentName(context, WallpaperRefreshJobService::class.java)
                )
                    .setOverrideDeadline(0L)
                    .setExtras(extras)
                    .build()

                if (scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS) {
                    if (source != null) {
                        NatureWallpaperManager.configureSource(context, source, customUrl?.takeIf { it.isNotEmpty() }, revision)
                    }
                    ScheduleResult.ACCEPTED
                } else {
                    ScheduleResult.FAILED
                }
            } catch (_: Exception) {
                ScheduleResult.FAILED
            }
        }
    }
}
