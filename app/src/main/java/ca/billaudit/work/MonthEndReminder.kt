package ca.billaudit.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import ca.billaudit.BillAuditApp
import ca.billaudit.MainActivity
import ca.billaudit.R
import ca.billaudit.core.Money
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Runs once a day; on the 1st of each month it sends "Your <last month> audit is ready". */
class MonthEndWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val today = LocalDate.now()
        if (today.dayOfMonth != 1) return Result.success()
        val month = YearMonth.from(today).minusMonths(1)
        val repo = (applicationContext as BillAuditApp).repository
        val report = repo.buildAudit(month, today)
        if (report.receiptCount > 0) {
            val alerts = report.findings.count { it.severity != ca.billaudit.core.Severity.INFO }
            val text = "Spent ${Money.format(report.totalCents)} on ${report.receiptCount} bills" +
                if (alerts > 0) " · $alerts thing${if (alerts == 1) "" else "s"} to check" else " · no issues found"
            MonthEndReminder.notify(applicationContext, month, text)
        }
        return Result.success()
    }
}

object MonthEndReminder {
    private const val CHANNEL = "month_end_audit"
    private const val WORK = "month_end_audit_daily"

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL, "Month-end audit", NotificationManager.IMPORTANCE_DEFAULT)
            channel.description = "Tells you when last month's audit report is ready"
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    /** Daily check at about 9 AM local time. */
    fun schedule(context: Context) {
        val now = LocalDateTime.now()
        var next = now.toLocalDate().atTime(9, 0)
        if (!next.isAfter(now)) next = next.plusDays(1)
        val request = PeriodicWorkRequestBuilder<MonthEndWorker>(1, TimeUnit.DAYS)
            .setInitialDelay(Duration.between(now, next).toMillis(), TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun notify(context: Context, month: YearMonth, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_REPORT_MONTH, month.toString())
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pending = PendingIntent.getActivity(context, month.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title = "Your ${month.format(DateTimeFormatter.ofPattern("MMMM", Locale.CANADA))} audit is ready"
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_receipt)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(month.hashCode(), notification)
    }
}
