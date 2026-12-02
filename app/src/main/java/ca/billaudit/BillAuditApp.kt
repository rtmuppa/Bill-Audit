package ca.billaudit

import android.app.Application
import ca.billaudit.data.AppDatabase
import ca.billaudit.data.Repository
import ca.billaudit.work.MonthEndReminder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class BillAuditApp : Application() {
    lateinit var repository: Repository
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        repository = Repository(AppDatabase.get(this))
        appScope.launch { repository.ensureDefaultCategories() }
        MonthEndReminder.createChannel(this)
        MonthEndReminder.schedule(this)
    }
}
