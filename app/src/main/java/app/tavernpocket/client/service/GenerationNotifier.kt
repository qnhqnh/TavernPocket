package app.tavernpocket.client.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.tavernpocket.client.MainActivity
import app.tavernpocket.client.R
import app.tavernpocket.client.data.TavernPrefs

/**
 * Posts high-priority heads-up banner notifications when SillyTavern finishes generating
 * a reply while the app is in the background, with optional privacy mode.
 */
class GenerationNotifier(
    private val context: Context,
    private val prefs: TavernPrefs
) {
    private val appContext = context.applicationContext
    private val manager =
        appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        ensureChannel()
    }

    fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun notifyComplete(charName: String?, previewText: String?, isTest: Boolean = false) {
        if (!hasNotificationPermission()) return
        ensureChannel()

        val title: String
        val body: String
        if (isTest) {
            title = if (prefs.notifyPrivacyMode) {
                "酒馆口袋 · 新回复已生成（测试）"
            } else {
                "酒馆角色 · 回复已完成（测试）"
            }
            body = if (prefs.notifyPrivacyMode) {
                "隐私防社死模式已开启，点击此横幅可直接切回酒馆。"
            } else {
                "如果看到顶部悬浮横幅，说明后台生成完成弹窗已配置成功！"
            }
        } else if (prefs.notifyPrivacyMode) {
            title = "酒馆口袋 · 新回复已生成"
            body = "后台输出已完成，点击返回酒馆继续阅读"
        } else {
            val safeName = charName?.trim().orEmpty().ifEmpty { "酒馆角色" }
            val safePreview = previewText?.trim().orEmpty().ifEmpty { "新回复已生成，点击查看" }
            title = "$safeName 已回复"
            body = safePreview
        }

        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            appContext,
            1002,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_lantern)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        manager.notify(NOTIFICATION_ID, notification)
    }

    fun clear() {
        manager.cancel(NOTIFICATION_ID)
    }

    private fun ensureChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "酒馆生成完成弹窗提醒",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "后台 AI 回复生成完成时弹出顶部悬浮横幅通知"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 120, 80, 120)
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "tavern_pocket_gen_complete"
        private const val NOTIFICATION_ID = 1002
    }
}
