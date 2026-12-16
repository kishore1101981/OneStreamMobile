package com.example.onestreammobile

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.StorageController
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

private const val CISCO_PACKAGE = "com.cisco.anyconnect.vpn.android.avf"
private const val GITHUB_LATEST_RELEASE_API =
    "https://api.github.com/repos/kishore1101981/OneStreamMobile/releases/latest"

data class AppUpdateInfo(
    val latestVersion: String,
    val downloadUrl: String
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val darkTheme = isSystemInDarkTheme()
            val colorScheme = if (darkTheme) {
                darkColorScheme(
                    primary = Color(0xFF60A5FA),
                    background = Color(0xFF0F172A),
                    surface = Color(0xFF0F172A),
                    surfaceVariant = Color(0xFF1E293B),
                    onBackground = Color(0xFFF8FAFC),
                    onSurface = Color(0xFFF8FAFC),
                    onSurfaceVariant = Color(0xFFCBD5E1),
                    outline = Color(0xFF475569)
                )
            } else {
                lightColorScheme(
                    primary = Color(0xFF005596),
                    background = Color.White,
                    surface = Color.White,
                    surfaceVariant = Color(0xFFF3F4F6),
                    onBackground = Color(0xFF111827),
                    onSurface = Color(0xFF111827),
                    onSurfaceVariant = Color(0xFF374151),
                    outline = Color(0xFFBDBDBD)
                )
            }

            MaterialTheme(colorScheme = colorScheme) {
                OneStreamApp()
            }
        }
    }
}

fun normalizeOneStreamWebUrl(rawInput: String): String {
    var url = rawInput.trim()
    if (!url.startsWith("http://") && !url.startsWith("https://")) {
        url = "https://$url"
    }
    url = url.trimEnd('/')
    return when {
        url.endsWith("/onestreamweb", ignoreCase = true) ->
            url.dropLast("/onestreamweb".length) + "/applications"
        url.endsWith("/applications", ignoreCase = true) -> url
        else -> "$url/applications"
    }
}

fun isVpnConnected(context: Context): Boolean {
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    @Suppress("DEPRECATION")
    return cm.allNetworks.any { network ->
        val caps = cm.getNetworkCapabilities(network)
        caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }
}

fun isCiscoInstalled(context: Context): Boolean {
    return context.packageManager.getLaunchIntentForPackage(CISCO_PACKAGE) != null
}

fun launchCiscoSecureClient(context: Context) {
    val launchIntent = context.packageManager.getLaunchIntentForPackage(CISCO_PACKAGE)
    if (launchIntent != null) {
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
    }
}

fun disconnectCiscoVpn(context: Context) {
    if (!isVpnConnected(context)) return
    try {
        val disconnectIntent = Intent(Intent.ACTION_VIEW, Uri.parse("anyconnect://disconnect")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(disconnectIntent)
    } catch (_: Exception) {
        launchCiscoSecureClient(context)
    }
}

fun openCiscoInPlayStore(context: Context) {
    try {
        val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$CISCO_PACKAGE")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(marketIntent)
    } catch (_: Exception) {
        val webIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://play.google.com/store/apps/details?id=$CISCO_PACKAGE")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(webIntent)
    }
}

fun getAppVersion(context: Context): String {
    return try {
        val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        "v${pInfo.versionName ?: "1.0.1"}"
    } catch (_: Exception) {
        "v1.0.1"
    }
}

private fun parseBuildNumber(version: String): Int {
    return version.removePrefix("v").substringAfterLast(".").toIntOrNull() ?: 0
}

private suspend fun checkForAppUpdate(currentVersion: String): AppUpdateInfo? =
    withContext(Dispatchers.IO) {
        try {
            val conn = (URL(GITHUB_LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Accept", "application/vnd.github+json")
                connectTimeout = 8_000
                readTimeout = 8_000
            }
            if (conn.responseCode != 200) {
                conn.disconnect()
                return@withContext null
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val json = JSONObject(body)
            val tagName = json.optString("tag_name", "")
            val assets = json.optJSONArray("assets") ?: return@withContext null

            var apkUrl: String? = null
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name", "")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkUrl = asset.optString("browser_download_url", "")
                    break
                }
            }

            if (!apkUrl.isNullOrBlank() && parseBuildNumber(tagName) > parseBuildNumber(currentVersion)) {
                AppUpdateInfo(latestVersion = tagName, downloadUrl = apkUrl)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

private suspend fun downloadAndInstallApk(context: Context, downloadUrl: String): Boolean =
    withContext(Dispatchers.IO) {
        try {
            val apkFile = File(context.cacheDir, "onestream_update.apk")
            if (apkFile.exists()) apkFile.delete()

            val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 30_000
            }
            conn.inputStream.use { input ->
                FileOutputStream(apkFile).use { output ->
                    input.copyTo(output)
                }
            }
            conn.disconnect()

            withContext(Dispatchers.Main) {
                val apkUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.provider",
                    apkFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(installIntent)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

@Composable
fun OneStreamHeaderTitle() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Image(
            painter = painterResource(id = R.mipmap.ic_launcher),
            contentDescription = "OneStream Logo",
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(6.dp))
        )
        Text(
            text = "OneStream",
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White
        )
    }
}

@Composable
fun HeaderPill(
    text: String,
    backgroundColor: Color = Color(0xFF374151),
    onClick: (() -> Unit)? = null
) {
    Surface(
        color = backgroundColor,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .padding(end = 6.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
    ) {
        Text(
            text = text,
            color = Color(0xFFE5E7EB),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun OneStreamDesktopButton(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(3.dp),
        border = BorderStroke(
            1.dp,
            if (enabled) colors.outline else colors.outline.copy(alpha = 0.4f)
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (enabled) colors.surfaceVariant else colors.surface,
            contentColor = colors.onSurface,
            disabledContainerColor = colors.surface,
            disabledContentColor = colors.onSurface.copy(alpha = 0.38f)
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        modifier = modifier.height(38.dp)
    ) {
        Text(text = text, fontSize = 14.sp, fontWeight = FontWeight.Normal)
    }
}

@Composable
fun OneStreamApp() {
    var activeWorkspaceUrl by remember { mutableStateOf<String?>(null) }

    if (activeWorkspaceUrl == null) {
        LogonScreen(
            onLaunchWorkspace = { resolvedUrl -> activeWorkspaceUrl = resolvedUrl }
        )
    } else {
        OneStreamGeckoWorkspaceScreen(
            workspaceUrl = activeWorkspaceUrl!!,
            onLogoff = { activeWorkspaceUrl = null }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogonScreen(onLaunchWorkspace: (String) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("onestream_prefs", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    val appVersion = remember { getAppVersion(context) }
    val darkTheme = isSystemInDarkTheme()

    val defaultServer = "https://boydcorp.onestreamcloud.com"
    var serverAddress by remember {
        mutableStateOf(prefs.getString("last_server", defaultServer) ?: defaultServer)
    }
    var savedServers by remember {
        mutableStateOf<List<String>>(
            (prefs.getStringSet("saved_servers", setOf(defaultServer)) ?: setOf(defaultServer))
                .toList()
                .sorted()
        )
    }
    var showServerMenu by remember { mutableStateOf(false) }
    var showCiscoInstallDialog by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var isDownloadingUpdate by remember { mutableStateOf(false) }
    var isChecking by remember { mutableStateOf(false) }
    var isConnected by remember { mutableStateOf(false) }
    var resolvedWebUrl by remember { mutableStateOf<String?>(null) }
    var statusText by remember { mutableStateOf<String?>(null) }

    val lifecycleOwner = context as? LifecycleOwner
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && availableUpdate == null && !isDownloadingUpdate) {
                scope.launch {
                    val found = checkForAppUpdate(appVersion)
                    if (found != null) {
                        availableUpdate = found
                    }
                }
            }
        }
        lifecycleOwner?.lifecycle?.addObserver(observer)
        onDispose {
            lifecycleOwner?.lifecycle?.removeObserver(observer)
        }
    }

    fun handleLaunchOneStream() {
        when {
            isVpnConnected(context) -> {
                resolvedWebUrl?.let(onLaunchWorkspace)
            }
            !isCiscoInstalled(context) -> {
                statusText = "Cisco Secure Client is required to connect to Boydcorp VPN."
                showCiscoInstallDialog = true
            }
            else -> {
                statusText = "Boydcorp VPN not detected. Opening Cisco Secure Client..."
                launchCiscoSecureClient(context)
            }
        }
    }

    availableUpdate?.let { update ->
        AlertDialog(
            onDismissRequest = { if (!isDownloadingUpdate) availableUpdate = null },
            title = { Text("Update Available (${update.latestVersion})") },
            text = {
                if (isDownloadingUpdate) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Downloading update...")
                    }
                } else {
                    Text("A newer version of OneStream Mobile is available. Update now without uninstalling?")
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isDownloadingUpdate,
                    onClick = {
                        scope.launch {
                            isDownloadingUpdate = true
                            val ok = downloadAndInstallApk(context, update.downloadUrl)
                            isDownloadingUpdate = false
                            if (ok) {
                                availableUpdate = null
                            } else {
                                Toast.makeText(context, "Download failed. Try again.", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                ) {
                    Text("Update Now")
                }
            },
            dismissButton = {
                if (!isDownloadingUpdate) {
                    TextButton(onClick = { availableUpdate = null }) {
                        Text("Later")
                    }
                }
            }
        )
    }

    if (showCiscoInstallDialog) {
        AlertDialog(
            onDismissRequest = { showCiscoInstallDialog = false },
            title = { Text("Cisco Secure Client Required") },
            text = {
                Text(
                    "Cisco Secure Client is not installed on this device. " +
                    "Please install it first to connect to the Boydcorp VPN before logging into OneStream."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCiscoInstallDialog = false
                        openCiscoInPlayStore(context)
                    }
                ) {
                    Text("Install from Play Store")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCiscoInstallDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { OneStreamHeaderTitle() },
                actions = {
                    HeaderPill(
                        text = appVersion,
                        onClick = {
                            scope.launch {
                                Toast.makeText(context, "Checking for updates...", Toast.LENGTH_SHORT).show()
                                val found = checkForAppUpdate(appVersion)
                                if (found != null) {
                                    availableUpdate = found
                                } else {
                                    Toast.makeText(context, "You are on the latest version ($appVersion).", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF1F2937),
                    titleContentColor = Color.White
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(20.dp)
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Authentication",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Server Address",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = serverAddress,
                        onValueChange = { serverAddress = it },
                        enabled = !isConnected,
                        singleLine = true,
                        shape = RoundedCornerShape(2.dp),
                        modifier = Modifier.weight(1f)
                    )

                    Box {
                        OneStreamDesktopButton(
                            text = "...",
                            enabled = !isConnected && savedServers.isNotEmpty(),
                            onClick = { showServerMenu = true },
                            modifier = Modifier.width(48.dp).height(52.dp)
                        )
                        DropdownMenu(
                            expanded = showServerMenu,
                            onDismissRequest = { showServerMenu = false }
                        ) {
                            savedServers.forEach { server ->
                                DropdownMenuItem(
                                    text = { Text(server) },
                                    onClick = {
                                        serverAddress = server
                                        showServerMenu = false
                                    }
                                )
                            }
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OneStreamDesktopButton(
                    text = if (isChecking) "Connecting..." else "Connect",
                    enabled = !isChecking && !isConnected && serverAddress.isNotBlank(),
                    onClick = {
                        scope.launch {
                            if (!isVpnConnected(context)) {
                                if (!isCiscoInstalled(context)) {
                                    statusText = "Cisco Secure Client is required to connect to Boydcorp VPN."
                                    showCiscoInstallDialog = true
                                } else {
                                    statusText = "Boydcorp VPN not detected. Opening Cisco Secure Client..."
                                    launchCiscoSecureClient(context)
                                }
                                return@launch
                            }

                            isChecking = true
                            statusText = "Checking Boydcorp network & OneStream server..."
                            val trimmed = serverAddress.trim()
                            val targetUrl = normalizeOneStreamWebUrl(trimmed)
                            val reachable = checkServerReachability(targetUrl)
                            if (reachable) {
                                val updatedSet = (savedServers + trimmed).toSet()
                                prefs.edit()
                                    .putString("last_server", trimmed)
                                    .putStringSet("saved_servers", updatedSet)
                                    .apply()
                                savedServers = updatedSet.toList().sorted()
                                resolvedWebUrl = targetUrl
                                isConnected = true
                                statusText = "Connected to Boydcorp network. Tap Logon for Azure SSO."
                            } else {
                                isConnected = false
                                statusText = "Unable to reach server. Verify URL or Boydcorp VPN."
                            }
                            isChecking = false
                        }
                    }
                )

                OneStreamDesktopButton(
                    text = "Disconnect",
                    enabled = isConnected,
                    onClick = {
                        isConnected = false
                        resolvedWebUrl = null
                        statusText = "Disconnected."
                    }
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OneStreamDesktopButton(
                    text = "Logon",
                    enabled = isConnected && resolvedWebUrl != null,
                    onClick = { handleLaunchOneStream() }
                )

                OneStreamDesktopButton(
                    text = "Logoff",
                    enabled = isConnected,
                    onClick = {
                        isConnected = false
                        resolvedWebUrl = null
                        statusText = "Logged off. Disconnecting VPN..."
                        disconnectCiscoVpn(context)
                    }
                )
            }

            statusText?.let { msg ->
                val okColor = if (darkTheme) Color(0xFF4ADE80) else Color(0xFF15803D)
                val errColor = if (darkTheme) Color(0xFFF87171) else Color(0xFFB91C1C)
                Text(
                    text = msg,
                    color = if (isConnected) okColor else errColor,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

private suspend fun checkServerReachability(urlString: String): Boolean =
    withContext(Dispatchers.IO) {
        try {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                instanceFollowRedirects = false
            }
            val code = conn.responseCode
            conn.disconnect()
            code in 200..499
        } catch (_: Exception) {
            false
        }
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OneStreamGeckoWorkspaceScreen(
    workspaceUrl: String,
    onLogoff: () -> Unit
) {
    val context = LocalContext.current
    val appVersion = remember { getAppVersion(context) }
    var sessionRef by remember { mutableStateOf<GeckoSession?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var canGoBack by remember { mutableStateOf(false) }
    var isDesktopMode by remember { mutableStateOf(true) }

    BackHandler(enabled = canGoBack) {
        sessionRef?.goBack()
    }

    DisposableEffect(Unit) {
        onDispose {
            sessionRef?.close()
            sessionRef = null
        }
    }

    fun toggleViewMode() {
        val nextDesktop = !isDesktopMode
        isDesktopMode = nextDesktop
        sessionRef?.let { session ->
            session.settings.userAgentMode = if (nextDesktop) {
                GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
            } else {
                GeckoSessionSettings.USER_AGENT_MODE_MOBILE
            }
            session.settings.viewportMode = if (nextDesktop) {
                GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
            } else {
                GeckoSessionSettings.VIEWPORT_MODE_MOBILE
            }
            session.reload()
        }
        Toast.makeText(
            context,
            if (nextDesktop) "Switched to Desktop view" else "Switched to Mobile view",
            Toast.LENGTH_SHORT
        ).show()
    }

    fun performLogoff() {
        try {
            val runtime = GeckoRuntime.getDefault(context)
            runtime.storageController.clearData(StorageController.ClearFlags.ALL)
        } catch (_: Exception) { }
        sessionRef?.close()
        sessionRef = null
        onLogoff()
        disconnectCiscoVpn(context)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { OneStreamHeaderTitle() },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF1F2937),
                    titleContentColor = Color.White,
                    actionIconContentColor = Color.White
                ),
                actions = {
                    HeaderPill(
                        text = if (isDesktopMode) "Desktop" else "Mobile",
                        backgroundColor = Color(0xFF005596),
                        onClick = { toggleViewMode() }
                    )
                    HeaderPill(text = appVersion)
                    IconButton(onClick = { sessionRef?.reload() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                    IconButton(onClick = { performLogoff() }) {
                        Icon(Icons.Default.Logout, contentDescription = "Logoff and Disconnect VPN")
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            if (isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = { ctx ->
                    val runtime = GeckoRuntime.getDefault(ctx)
                    val settings = GeckoSessionSettings.Builder()
                        .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_DESKTOP)
                        .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_DESKTOP)
                        .build()

                    val session = GeckoSession(settings).apply {
                        progressDelegate = object : GeckoSession.ProgressDelegate {
                            override fun onPageStart(session: GeckoSession, url: String) {
                                isLoading = true
                            }

                            override fun onProgressChange(session: GeckoSession, progress: Int) {
                                isLoading = progress < 100
                            }

                            override fun onPageStop(session: GeckoSession, success: Boolean) {
                                isLoading = false
                            }
                        }

                        navigationDelegate = object : GeckoSession.NavigationDelegate {
                            override fun onCanGoBack(session: GeckoSession, canGoBackValue: Boolean) {
                                canGoBack = canGoBackValue
                            }
                        }
                    }

                    session.open(runtime)
                    sessionRef = session
                    session.loadUri(workspaceUrl)

                    GeckoView(ctx).apply {
                        setSession(session)
                    }
                }
            )
        }
    }
}
