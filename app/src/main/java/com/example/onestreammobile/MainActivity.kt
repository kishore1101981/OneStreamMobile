package com.example.onestreammobile

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.Environment
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
            fontSize = 19.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White
        )
    }
}

@Composable
fun VersionBadge(
    version: String,
    onClick: (() -> Unit)? = null
) {
    Surface(
        color = Color(0xFF374151),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .padding(end = 6.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
    ) {
        Text(
            text = version,
            color = Color(0xFFE5E7EB),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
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
        OneStreamWorkspaceScreen(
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
                    VersionBadge(
                        version = appVersion,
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
                        val cookieManager = CookieManager.getInstance()
                        cookieManager.removeAllCookies { cookieManager.flush() }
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

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OneStreamWorkspaceScreen(
    workspaceUrl: String,
    onLogoff: () -> Unit
) {
    val context = LocalContext.current
    val appVersion = remember { getAppVersion(context) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var errorBanner by remember { mutableStateOf<String?>(null) }
    var currentUrl by remember { mutableStateOf(workspaceUrl) }

    val desktopUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0"

    BackHandler {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        }
    }

    fun performLogoff() {
        val cookieManager = CookieManager.getInstance()
        cookieManager.removeAllCookies {
            cookieManager.flush()
        }
        webViewRef?.apply {
            clearCache(true)
            clearHistory()
            clearFormData()
        }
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
                    VersionBadge(version = appVersion)
                    IconButton(onClick = {
                        errorBanner = null
                        webViewRef?.reload()
                    }) {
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

            errorBanner?.let { err ->
                Surface(
                    color = Color(0xFFFEE2E2),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "$err\nURL: $currentUrl",
                        color = Color(0xFF991B1B),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        webViewRef = this

                        val cookieManager = CookieManager.getInstance()
                        cookieManager.setAcceptCookie(true)
                        cookieManager.setAcceptThirdPartyCookies(this, true)

                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            databaseEnabled = true
                            allowContentAccess = true
                            userAgentString = desktopUserAgent
                            useWideViewPort = true
                            loadWithOverviewMode = true
                            javaScriptCanOpenWindowsAutomatically = true
                            setSupportMultipleWindows(false)
                            builtInZoomControls = true
                            displayZoomControls = false
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        }

                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                isLoading = false
                                if (url != null) currentUrl = url
                                cookieManager.flush()
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val uri = request?.url ?: return false
                                currentUrl = uri.toString()
                                val scheme = uri.scheme?.lowercase()

                                if (scheme == "http" || scheme == "https") {
                                    return false
                                }

                                return try {
                                    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(intent)
                                    true
                                } catch (_: Exception) {
                                    errorBanner = "Cannot open app link: $scheme://"
                                    true
                                }
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                if (request?.isForMainFrame == true) {
                                    isLoading = false
                                    errorBanner = "Load Error (${error?.errorCode}): ${error?.description}"
                                }
                            }

                            override fun onReceivedHttpError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                errorResponse: WebResourceResponse?
                            ) {
                                if (request?.isForMainFrame == true) {
                                    isLoading = false
                                    errorBanner = "HTTP Error ${errorResponse?.statusCode}: ${errorResponse?.reasonPhrase}"
                                }
                            }

                            override fun onReceivedSslError(
                                view: WebView?,
                                handler: SslErrorHandler?,
                                error: SslError?
                            ) {
                                isLoading = false
                                errorBanner = "SSL Certificate Error: ${error?.primaryError}"
                                handler?.cancel()
                            }
                        }

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                isLoading = newProgress < 100
                            }

                            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                    errorBanner = "JS Error: ${consoleMessage.message()}"
                                }
                                return super.onConsoleMessage(consoleMessage)
                            }
                        }

                        setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                            val request = DownloadManager.Request(Uri.parse(url)).apply {
                                setMimeType(mimeType)
                                addRequestHeader("Cookie", CookieManager.getInstance().getCookie(url))
                                addRequestHeader("User-Agent", userAgent)
                                setTitle(URLUtil.guessFileName(url, contentDisposition, mimeType))
                                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                                setDestinationInExternalPublicDir(
                                    Environment.DIRECTORY_DOWNLOADS,
                                    URLUtil.guessFileName(url, contentDisposition, mimeType)
                                )
                            }
                            val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                            dm.enqueue(request)
                            Toast.makeText(ctx, "Downloading report...", Toast.LENGTH_SHORT).show()
                        }

                        loadUrl(workspaceUrl)
                    }
                }
            )
        }
    }
}
