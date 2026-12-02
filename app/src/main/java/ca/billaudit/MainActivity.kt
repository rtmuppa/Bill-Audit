package ca.billaudit

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import ca.billaudit.ui.BillAuditTheme
import ca.billaudit.ui.CategoriesScreen
import ca.billaudit.ui.HomeScreen
import ca.billaudit.ui.ReportScreen
import ca.billaudit.ui.ReviewScreen
import java.time.YearMonth

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val reportMonth = intent.getStringExtra(EXTRA_REPORT_MONTH)
        val app = application as BillAuditApp
        setContent {
            BillAuditTheme { AppNavigation(app, reportMonth) }
        }
    }

    companion object {
        const val EXTRA_REPORT_MONTH = "report_month"
    }
}

@Composable
private fun AppNavigation(app: BillAuditApp, openReportMonth: String?) {
    val nav = rememberNavController()
    val repo = app.repository

    // Ask once for permission to show the month-end notification (Android 13+).
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val context = LocalContext.current
    var handledStart by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (handledStart) return@LaunchedEffect
        handledStart = true
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        if (openReportMonth != null) nav.navigate("report/$openReportMonth")
    }

    NavHost(navController = nav, startDestination = "home") {
        composable("home") {
            HomeScreen(
                repo = repo,
                onOpenBill = { id -> nav.navigate("review?id=$id") },
                onScanned = { path -> nav.navigate("review?path=${Uri.encode(path)}") },
                onAddManually = { nav.navigate("review") },
                onReport = { month -> nav.navigate("report/$month") },
                onCategories = { nav.navigate("categories") },
            )
        }
        composable(
            "review?path={path}&id={id}",
            arguments = listOf(
                navArgument("path") { type = NavType.StringType; nullable = true; defaultValue = null },
                navArgument("id") { type = NavType.LongType; defaultValue = -1L },
            ),
        ) { entry ->
            ReviewScreen(
                repo = repo,
                imagePath = entry.arguments?.getString("path"),
                billId = entry.arguments?.getLong("id") ?: -1L,
                onDone = { nav.popBackStack() },
            )
        }
        composable("report/{month}") { entry ->
            val month = entry.arguments?.getString("month")?.let { runCatching { YearMonth.parse(it) }.getOrNull() } ?: YearMonth.now()
            ReportScreen(repo = repo, initialMonth = month, onBack = { nav.popBackStack() })
        }
        composable("categories") {
            CategoriesScreen(repo = repo, onBack = { nav.popBackStack() })
        }
    }
}
