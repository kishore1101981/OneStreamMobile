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
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(primary = Color(0xFF005596))
            ) {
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
    val activeNetwork = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
    return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
}

fun launchCiscoSecureClient(context: Context) {
    val launchIntent = context.packageManager
        .getLaunchIntentForPackage("com.cisco.anyconnect.vpn.android.avf")
    if (launchIntent != null) {
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
    } else {
        Toast.makeText(
            context,
            "Cisco Secure Client is not installed on this device.",
            Toast.LENGTH_LONG
        ).show()
    }
}

fun getAppVersion(context: Context): String {
    return try {
        val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        "v${pInfo.versionName ?: "1.0"}"
    } catch (_: Exception) {
        "v1.0"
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

    val defaultServer = "https://boydcorp-test.onestreamcloud.com/onestreamweb"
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
    var isChecking by remember { mutableStateOf(false) }
    var isConnected by remember { mutableStateOf(false) }
    var resolvedWebUrl by remember { mutableStateOf<String?>(null) }
    var statusText by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("OneStream Logon") },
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
                .fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Authentication",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )

            Box {
                OutlinedTextField(
                    value = serverAddress,
                    onValueChange = { serverAddress = it },
                    enabled = !isConnected,
                    label = { Text("Server Address") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        if (savedServers.isNotEmpty() && !isConnected) {
                            IconButton(onClick = { showServerMenu = true }) {
                                Icon(Icons.Default.ArrowDropDown, contentDescription = "Saved Servers")
                            }
                        }
                    }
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

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    enabled = !isChecking && !isConnected && serverAddress.isNotBlank(),
                    onClick = {
                        scope.launch {
                            isChecking = true
                            statusText = "Connecting to OneStream server..."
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
                                statusText = "Connected. Ready for Azure SSO Logon."
                            } else {
                                isConnected = false
                                statusText = "Unable to reach server. Verify URL or corporate VPN."
                            }
                            isChecking = false
                        }
                    }
                ) {
                    if (isChecking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = Color.White
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("Connect")
                }

                OutlinedButton(
                    enabled = isConnected,
                    onClick = {
                        isConnected = false
                        resolvedWebUrl = null
                        statusText = "Disconnected."
                    }
                ) {
                    Text("Disconnect")
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            Button(
                enabled = isConnected && resolvedWebUrl != null,
                onClick = {
                    if (isVpnConnected(context)) {
                        resolvedWebUrl?.let(onLaunchWorkspace)
                    } else {
                        statusText = "Boydcorp VPN not detected. Opening Cisco Secure Client..."
                        launchCiscoSecureClient(context)
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Login, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Logon (Azure SSO)")
            }

            statusText?.let { msg ->
                Text(
                    text = msg,
                    color = if (isConnected) Color(0xFF15803D) else Color(0xFFB91C1C),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
            }

            Spacer(modifier = Modifier.weight(1f))

            Text(
                text = "App Version: $appVersion",
                style = MaterialTheme.typography.bodySmall,
                color = Color.Gray,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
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
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var desktopMode by remember { mutableStateOf(true) }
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
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("OneStream") },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF1F2937),
                    titleContentColor = Color.White,
                    actionIconContentColor = Color.White
                ),
                actions = {
                    IconButton(onClick = {
                        desktopMode = !desktopMode
                        webViewRef?.apply {
                            settings.userAgentString = if (desktopMode) desktopUserAgent else null
                            settings.useWideViewPort = desktopMode
                            settings.loadWithOverviewMode = desktopMode
                            reload()
                        }
                    }) {
                        Icon(
                            imageVector = if (desktopMode) Icons.Default.PhoneAndroid else Icons.Default.DesktopWindows,
                            contentDescription = "Toggle Desktop Mode"
                        )
                    }
                    IconButton(onClick = {
                        errorBanner = null
                        webViewRef?.reload()
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                    IconButton(onClick = { performLogoff() }) {
                        Icon(Icons.Default.Logout, contentDescription = "Logoff")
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
