package com.company.supportvisit.sync

import com.company.supportvisit.graph.GraphException
import java.io.File
import android.util.Log
import com.company.supportvisit.repository.TaskDeletions
import com.company.supportvisit.notifications.Notifier
import com.company.supportvisit.team.TeamSession
import android.content.Context
import com.company.supportvisit.app
import com.company.supportvisit.remote.RecordMapper
import com.company.supportvisit.remote.ServerApi
import com.company.supportvisit.settings.ServerSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Two-way sync of visit records and clients with the Support Visit server.
 * Push first (local changes win while they're pending), then pull everything changed since
 * the last cursor. Safe to call from the worker and from pull-to-refresh at the same time.
 */
object ServerSync {

    private const val TAG = "ServerSync"

    private const val FULL_TASK_SYNC_MS = 24L * 60 * 60 * 1000

    private val lock = Mutex()

    suspend fun pushAndPull(context: Context, api: ServerApi) = lock.withLock {
        withContext(Dispatchers.IO) {
            val visits = context.app.visitRepository
            val clients = context.app.clientRepository

            clients.getRemoteDirty().forEach { client ->
                api.putClient(RecordMapper.clientToJson(client))
                clients.markRemoteSynced(client)
            }
            visits.getRemoteDirtyVisits().forEach { visit ->
                api.putVisit(RecordMapper.visitToJson(visit))
                visits.markRemoteSynced(visit)
            }

            // Tasks: push changes, then pull (the server returns only tasks this member may see).
            val tasks = context.app.taskRepository
            TaskDeletions.pending(context).forEach { id ->
                try {
                    api.deleteTask(id)
                } catch (e: GraphException) {
                    // 404: never reached the server; 403: not ours to delete (it comes back on the
                    // next full sync); 410: already deleted. Anything else is retried later.
                    if (e.code != 404 && e.code != 403 && e.code != 410) throw e
                }
                TaskDeletions.done(context, id)
            }
            tasks.getRemoteDirty().forEach { task ->
                try {
                    api.putTask(RecordMapper.taskToJson(task))
                    tasks.markRemoteSynced(task)
                } catch (e: GraphException) {
                    when (e.code) {
                        410 -> tasks.deleteLocal(task.id) // deleted by someone else meanwhile
                        403 -> tasks.markRemoteSynced(task) // not allowed: the server's copy wins on the next full sync
                        else -> throw e
                    }
                }
            }
            val waitingToDelete = TaskDeletions.pending(context)
            // Once a day re-read every visible task from the start, so tasks this member can no
            // longer see (reassigned to someone else, or they lost access) leave this phone too.
            val now = System.currentTimeMillis()
            val fullTaskSync = now - ServerSettings.tasksFullSyncAt(context) > FULL_TASK_SYNC_MS
            var taskCursor = if (fullTaskSync) 0L else ServerSettings.tasksCursor(context)
            // The first pull after signing in brings every task at once: no notifications for those.
            val firstTaskSync = ServerSettings.tasksFullSyncAt(context) == 0L
            val me = TeamSession.userId(context)
            val seenTaskIds = HashSet<String>()
            do {
                val page = api.taskChanges(taskCursor)
                val (deleted, live) = page.items.partition { it.optBoolean("deleted") }
                // Server tombstones win over local edits: the task is gone for everyone.
                deleted.forEach { tasks.deleteLocal(it.optString("id")) }
                val remote = live.mapNotNull(RecordMapper::jsonToTask).filterNot { it.id in waitingToDelete }
                remote.forEach { seenTaskIds += it.id }
                val added = tasks.mergeRemote(remote)
                if (!firstTaskSync) {
                    added.filter { it.assigneeId == me && it.createdById != me && !it.done }
                        .forEach { Notifier.taskAssigned(context, it) }
                }
                taskCursor = page.cursor
                ServerSettings.setTasksCursor(context, taskCursor)
            } while (page.hasMore)
            if (fullTaskSync) {
                tasks.pruneNotVisible(seenTaskIds)
                ServerSettings.setTasksFullSyncAt(context, now)
            }

            var clientCursor = ServerSettings.clientsCursor(context)
            do {
                val page = api.clientChanges(clientCursor)
                clients.mergeRemote(page.items.filterNot { it.optBoolean("deleted") }.mapNotNull(RecordMapper::jsonToClient))
                clientCursor = page.cursor
                ServerSettings.setClientsCursor(context, clientCursor)
            } while (page.hasMore)

            syncReceipts(context, api)

            var visitCursor = ServerSettings.visitsCursor(context)
            do {
                val page = api.visitChanges(visitCursor)
                // Deleted on the server (account deletion): remove the local copy too.
                page.items.filter { it.optBoolean("deleted") }.forEach { visits.deleteLocal(it.getString("id")) }
                visits.mergeRemote(page.items.filterNot { it.optBoolean("deleted") }.mapNotNull(RecordMapper::jsonToVisit))
                visitCursor = page.cursor
                ServerSettings.setVisitsCursor(context, visitCursor)
            } while (page.hasMore)
        }
    }

    /**
     * Receipts: deletions, then edits (photo first), then changes from other phones, then photos
     * this phone is missing. A server without receipts yet (404) doesn't stop visits from syncing.
     */
    private suspend fun syncReceipts(context: Context, api: ServerApi) {
        val receipts = context.app.receiptRepository
        try {
            receipts.getRemoteDirty().forEach { r ->
                if (r.deleted) {
                    try {
                        api.deleteReceipt(r.id)
                    } catch (e: GraphException) {
                        if (e.code != 404) throw e // never reached the server
                    }
                    receipts.removeLocal(r.id)
                    return@forEach
                }
                var hasImage = r.hasRemoteImage
                val photo = r.imagePath?.let(::File)?.takeIf { it.exists() }
                if (photo != null && !r.hasRemoteImage) {
                    api.uploadReceiptImage(r.id, photo)
                    hasImage = true
                }
                try {
                    api.putReceipt(RecordMapper.receiptToJson(r, hasImage))
                    receipts.markRemoteSynced(r, hasImage)
                } catch (e: GraphException) {
                    if (e.code == 410) receipts.removeLocal(r.id) else throw e // deleted on another phone
                }
            }

            var cursor = ServerSettings.receiptsCursor(context)
            do {
                val page = api.receiptChanges(cursor)
                page.items.filter { it.optBoolean("deleted") }.forEach { receipts.removeLocal(it.optString("id")) }
                receipts.mergeRemote(page.items.filterNot { it.optBoolean("deleted") }.mapNotNull(RecordMapper::jsonToReceipt))
                cursor = page.cursor
                ServerSettings.setReceiptsCursor(context, cursor)
            } while (page.hasMore)

            receipts.missingImages().forEach { r ->
                val target = File(receipts.imageDir(), "${r.id}.jpg")
                if (api.downloadReceiptImage(r.id, target)) receipts.setImagePath(r.id, target.path)
            }
        } catch (e: GraphException) {
            if (e.code != 404) throw e
            Log.w(TAG, "Server has no receipts yet; skipping them")
        }
    }
}
