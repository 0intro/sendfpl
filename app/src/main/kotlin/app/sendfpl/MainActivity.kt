package app.sendfpl

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.LocaleList
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.core.os.BundleCompat
import androidx.lifecycle.DEFAULT_ARGS_KEY
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.sendfpl.bt.GarminDevices
import app.sendfpl.ui.AboutScreen
import app.sendfpl.ui.DeviceSheet
import app.sendfpl.ui.HomeScreen
import app.sendfpl.ui.LogSheet
import app.sendfpl.ui.SendFplTheme
import app.sendfpl.ui.SetupSheet
import app.sendfpl.ui.appLocale
import java.util.Locale
import kotlinx.coroutines.flow.first

class MainActivity : ComponentActivity() {

    /**
     * Its saved state starts empty. By default it would start with the launching intent's extras
     * and save them with the activity, a shared text of any length among them.
     */
    private val vm: MainViewModel by viewModels(extrasProducer = {
        MutableCreationExtras(defaultViewModelCreationExtras).apply {
            this[DEFAULT_ARGS_KEY] = Bundle()
        }
    })

    /**
     * The intent the composition has yet to read into the route box, as state, so a second one
     * delivered here is seen, and null once read. Saved with the activity: see [unread].
     */
    private var current by mutableStateOf<Intent?>(null)

    /** The radio can be switched from quick settings without the app pausing. */
    private val bluetoothState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_ON, BluetoothAdapter.STATE_OFF -> vm.refresh()
            }
        }
    }

    /**
     * French on a phone set to French first and English on any other, as on the iPhone, from
     * [appLocale] of the first of the phone's languages, which the default locale list holds in
     * the phone's order. Compose's strings read that list, and LocalLocale the activity's
     * configuration, whose list Android would start with the first language this APK has strings
     * for: French on a phone set to Luxembourgish, then French. Play installs the resources of each
     * of the phone's languages, and English is the base, so either locale has its resources.
     */
    @SuppressLint("AppBundleLocaleChanges")
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        val app = LocaleList(Locale.forLanguageTag(appLocale(LocaleList.getDefault()[0]?.toLanguageTag())))
        LocaleList.setDefault(app)
        applyOverrideConfiguration(Configuration().apply { setLocales(app) })
    }

    @OptIn(ExperimentalFoundationApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        // Smart selection pairs the word a long press selected with the text as it stands when
        // the finger lifts, and TextSelection.Request throws when that text has shrunk since,
        // which crashes the app (Compose Foundation 1.12.1 and 1.13.1).
        ComposeFoundationFlags.isSmartSelectionEnabled = false
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val saved = savedInstanceState
            ?.let { BundleCompat.getParcelable(it, UNREAD, Intent::class.java) }
        current = unread(savedInstanceState != null, saved, intent, intent.flags)
        setContent {
            SendFplTheme {
                App(vm, current) { current = null }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // A protected broadcast from system_server, which an unexported receiver would hear too:
        // exporting admits no other sender, and matches DeviceProbe, whose broadcasts come from
        // the Bluetooth process and need it.
        ContextCompat.registerReceiver(
            this,
            bluetoothState,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
    }

    override fun onStop() {
        unregisterReceiver(bluetoothState)
        vm.stopSweep()
        super.onStop()
    }

    /** Back from Settings, a permission dialog or the Bluetooth prompt, look again. */
    override fun onResume() {
        super.onResume()
        vm.refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putParcelable(UNREAD, current)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        current = intent
    }

    private companion object {
        const val UNREAD = "unread-intent"
    }
}

private enum class Sheet { NONE, DEVICES, LOG, SETUP }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun App(vm: MainViewModel, intent: Intent?, onIntentConsumed: () -> Unit) {
    val state by vm.state.collectAsState()
    val route by vm.controller.state.collectAsState()
    var sheet by rememberSaveable { mutableStateOf(Sheet.NONE) }
    // The About page takes the home screen's place, and the home screen keeps its saved state,
    // where its scroll is, for when the page closes.
    var aboutOpen by rememberSaveable { mutableStateOf(false) }
    val screens = rememberSaveableStateHolder()
    val context = LocalContext.current

    // Each of these returns through onResume, which refreshes.
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {}
    val bluetoothLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {}
    val routeFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let(vm::importRouteFile) }
    val credentialLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            vm.importCredential(it)
            sheet = Sheet.NONE
        }
    }

    LaunchedEffect(state.permissionsGranted) {
        if (!state.permissionsGranted && !vm.permissionAsked) {
            vm.permissionAsked = true
            permissionLauncher.launch(GarminDevices.requiredPermissions.toTypedArray())
        }
    }

    // An intent arriving during a transfer waits for it rather than change the route under it.
    LaunchedEffect(intent) {
        val i = intent ?: return@LaunchedEffect
        vm.controller.state.first { !it.busy }
        when (i.action) {
            // A file wins over text, which a share of a file can carry beside it.
            Intent.ACTION_SEND -> {
                val stream = IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java)
                if (stream != null) vm.importRouteFiles(listOfNotNull(readable(stream)))
                else i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.let(vm.controller::acceptSharedText)
            }
            // Below API 34 the list is handed over unchecked, whatever its sender put in it.
            Intent.ACTION_SEND_MULTIPLE -> vm.importRouteFiles(
                IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java)
                    .orEmpty().filterIsInstance<Uri>().mapNotNull(::readable),
            )
            Intent.ACTION_VIEW -> {
                val data = i.data
                if (data?.scheme == "sendfpl") vm.controller.acceptLink(data.toString())
                else data?.let(::readable)?.let(vm::importRouteFile)
            }
        }
        // A route arriving is shown, not left behind the About page.
        when (i.action) {
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_VIEW -> aboutOpen = false
        }
        onIntentConsumed()
    }

    if (aboutOpen) {
        AboutScreen(
            version = BuildConfig.VERSION_NAME,
            onBack = { aboutOpen = false },
            onOpenSetup = { sheet = Sheet.SETUP },
            onOpenLink = { context.start(Intent(Intent.ACTION_VIEW, it.toUri())) },
        )
    } else {
        screens.SaveableStateProvider("home") {
            HomeScreen(
                state = home(state, route),
                onRouteChange = vm.controller::setRoute,
                // Providers disagree about the MIME type of these, and .pln has none, so accept
                // anything and sniff.
                onPickRouteFile = { routeFileLauncher.launch(arrayOf("*/*")) },
                onSend = vm::send,
                onCancel = vm.controller::cancelSend,
                onOpenDevices = {
                    vm.refresh()
                    sheet = Sheet.DEVICES
                },
                onOpenLog = { sheet = Sheet.LOG },
                onOpenSetup = { sheet = Sheet.SETUP },
                onOpenAbout = { aboutOpen = true },
                onGrantPermission = {
                    permissionLauncher.launch(GarminDevices.requiredPermissions.toTypedArray())
                },
                onOpenAppSettings = {
                    // Where a pilot has to go once Android has stopped showing the permission
                    // dialog, which it does after the second refusal and never says.
                    context.start(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null),
                        )
                    )
                },
                onEnableBluetooth = {
                    try {
                        bluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                    } catch (e: ActivityNotFoundException) {
                        context.start(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    }
                },
            )
        }
    }

    if (sheet != Sheet.NONE) {
        ModalBottomSheet(onDismissRequest = { sheet = Sheet.NONE }) {
            when (sheet) {
                Sheet.DEVICES -> DeviceSheet(
                    state = state,
                    route = route,
                    onSelect = {
                        vm.select(it)
                        sheet = Sheet.NONE
                    },
                    onRefresh = { vm.refresh(force = true) },
                    onRetry = vm::retry,
                    onSelectProfile = vm.controller::selectProfile,
                    onShowAllDevices = vm::setShowAllDevices,
                )

                Sheet.LOG -> LogSheet(lines = route.log, onClear = vm.controller::clearLog)

                Sheet.SETUP -> SetupSheet(
                    credentialPresent = route.credentialPresent == true,
                    onImport = { credentialLauncher.launch(arrayOf("application/json", "*/*")) },
                    onForget = vm.controller::forgetCredential,
                )

                Sheet.NONE -> Unit
            }
        }
    }
}

/**
 * The intent a starting activity has yet to read. A recreated activity reads the one it [saved],
 * if any: the system hands it the intent that [launched] the activity, which after a process death
 * is the first, whatever came since, and reading that again would replace the route in the box.
 * Otherwise the one that launched it, unless Recents relaunched a task that Back finished, which
 * hands it its first intent again.
 */
internal fun <T> unread(restored: Boolean, saved: T?, launched: T, flags: Int): T? = when {
    restored -> saved
    flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0 -> null
    else -> launched
}

/**
 * [uri] if it is a `content:` URI. A `file:` one names a path this app cannot read, or one in its
 * private storage that no other app should be able to point it at.
 */
private fun readable(uri: Uri): Uri? = uri.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }

/** Open a screen of the system's, or a browser, either of which a stripped down build may lack. */
private fun Context.start(intent: Intent) {
    try {
        startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        // Nothing to open, and nothing better to offer.
    }
}
