package il.smsbridge.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.*
import java.util.concurrent.TimeUnit

/**
 * "Message sent" notifications. The server pushes only a notice id (type "sms_sent");
 * this app then fetches the sender name and text over the authenticated /device/notice
 * endpoint, so the message content never travels through the push service.
 */
object SentNotices {
    private const val CHANNEL_ID = "sms-bridge-sent"
    private val ID_REGEX = Regex("[A-Za-z0-9_-]{1,128}")

    fun isValidId(id: String) = ID_REGEX.matches(id)

    fun enqueue(ctx: Context, noticeId: String) {
        if (!isValidId(noticeId)) return
        val request = OneTimeWorkRequestBuilder<NoticeWorker>()
            .setInputData(workDataOf("id" to noticeId))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .build()
        // KEEP: a duplicate push for the same message must not queue a second notification.
        WorkManager.getInstance(ctx).enqueueUniqueWork("notice-$noticeId", ExistingWorkPolicy.KEEP, request)
    }

    /**
     * Sender name present: it is the (bold) notification title and the message is the body.
     * No sender name: only the full message text is shown.
     */
    fun show(ctx: Context, noticeId: String, senderName: String, text: String, createdAt: Long) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = ctx.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL_ID, "הודעות שנשלחו", NotificationManager.IMPORTANCE_DEFAULT))

        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val name = senderName.trim()
        val notification = Notification.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle(if (name.isNotEmpty()) name else "SMS Bridge")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setWhen(createdAt)
            .setShowWhen(true)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        // Same id -> same notification, so a retried fetch can never show it twice.
        manager.notify(noticeId.hashCode(), notification)
    }
}

class NoticeWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val id = inputData.getString("id") ?: return Result.failure()
        if (!SentNotices.isValidId(id)) return Result.failure()
        if (BridgeStore.token(applicationContext).isBlank()) return Result.success()
        return try {
            val notice = BridgeApi.get(applicationContext, "/device/notice?id=$id")
            SentNotices.show(
                applicationContext, id,
                notice.optString("senderName"),
                notice.optString("text"),
                notice.optLong("createdAt", System.currentTimeMillis()))
            Result.success()
        } catch (e: IllegalStateException) {
            // 400/401/403/404: not approved, revoked or expired notice. Retrying will not help.
            if (e.message?.contains("HTTP 40") == true || runAttemptCount >= MAX_ATTEMPTS) Result.failure()
            else Result.retry()
        } catch (_: Exception) {
            if (runAttemptCount >= MAX_ATTEMPTS) Result.failure() else Result.retry()
        }
    }

    private companion object { const val MAX_ATTEMPTS = 5 }
}
