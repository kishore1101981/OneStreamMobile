package com.example.onestreammobile

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

private const val CISCO_PACKAGE = "com.cisco.anyconnect.vpn.android.avf"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    primary = Color(0xFF005596),
                    background = Color.White,
                    surface = Color.White
                )
            ) {
                LogonScreen()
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

fun openOneStreamInCustomTab(context: Context, url: String) {
    val toolbarColor = android.graphics.Color.parseColor("#1F2937")
    val colorParams = CustomTabColorSchemeParams.Builder()
        .setToolbarColor(toolbarColor)
        .build()

    val customTabsIntent = CustomTabsIntent.Builder()
        .setDefaultColorSchemeParams(colorParams)
        .setShowTitle(true)
        .build()

    // Prefer Microsoft Edge if installed; otherwise fall back to default browser
    try {
        customTabsIntent.intent.setPackage("com.microsoft.emmx")
        customTabsIntent.launchUrl(context, Uri.parse(url))
    } catch (_: Exception) {
        customTabsIntent.intent.setPackage(null)
        customTabsIntent.launchUrl(context, Uri.parse(url))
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
fun OneStreamDesktopButton(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(3.dp),
        border = BorderStroke(
            1.dp,
            if (enabled) Color(0xFFBDBDBD) else Color(0xFFE0E0E0)
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (enabled) Color(0xFFF3F4F6) else Color(0xFFFAFAFA),
            contentColor = Color(0xFF111827),
            disabledContainerColor = Color(0xFFFAFAFA),
            disabledContentColor = Color(0xFF9CA3AF)
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        modifier = modifier.height(38.dp)
    ) {
        Text(text = text, fontSize = 14.sp, fontWeight = FontWeight.Normal)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogonScreen() {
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
    var showCiscoInstallDialog by remember { mutableStateOf(false) }
    var isChecking by remember { mutableStateOf(false) }
    var isConnected by remember { mutableStateOf(false) }
    var resolvedWebUrl by remember { mutableStateOf<String?>(null) }
    var selectedApplication by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf<String?>(null) }

    fun handleLaunchOneStream() {
        when {
            isVpnConnected(context) -> {
                resolvedWebUrl?.let { url ->
                    openOneStreamInCustomTab(context, url)
                }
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
        containerColor = Color.White,
        topBar = {
            TopAppBar(
                title = { Text("OneStream") },
                actions = {
                    Surface(
                        color = Color(0xFF374151),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.padding(end = 12.dp)
                    ) {
                        Text(
                            text = appVersion,
                            color = Color(0xFFE5E7EB),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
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
                .background(Color.White),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Authentication",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF111827)
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Server Address",
                    fontSize = 14.sp,
                    color = Color(0xFF374151)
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

            // Row 1: Connect | Disconnect
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OneStreamDesktopButton(
                    text = if (isChecking) "Connecting..." else "Connect",
                    enabled = !isChecking && !isConnected && serverAddress.isNotBlank(),
                    onClick = {
                        scope.launch {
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
                                selectedApplication = "Select after Azure SSO Logon"
                                isConnected = true
                                statusText = "Connected. Click Logon to sign in via Azure SSO."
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
                        selectedApplication = ""
                        statusText = "Disconnected."
                    }
                )
            }

            // Row 2: Logon | Logoff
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
                        statusText = "Use Sign Out inside OneStream to end your SSO session."
                    }
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Application section
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Application",
                    fontSize = 14.sp,
                    color = Color(0xFF374151)
                )

                OutlinedTextField(
                    value = selectedApplication,
                    onValueChange = {},
                    readOnly = true,
                    enabled = isConnected,
                    singleLine = true,
                    shape = RoundedCornerShape(2.dp),
                    trailingIcon = {
                        Icon(Icons.Default.ArrowDropDown, contentDescription = null)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            OneStreamDesktopButton(
                text = "Open Application",
                enabled = isConnected && resolvedWebUrl != null,
                onClick = { handleLaunchOneStream() }
            )

            statusText?.let { msg ->
                Text(
                    text = msg,
                    color = if (isConnected) Color(0xFF15803D) else Color(0xFFB91C1C),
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
