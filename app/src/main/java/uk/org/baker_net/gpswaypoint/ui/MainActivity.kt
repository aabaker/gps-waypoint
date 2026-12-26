package uk.org.baker_net.gpswaypoint.ui

import android.Manifest
import android.content.*
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.net.Uri
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import uk.org.baker_net.gpswaypoint.R
import uk.org.baker_net.gpswaypoint.data.PreferencesRepository
import uk.org.baker_net.gpswaypoint.databinding.ActivityMainBinding
import uk.org.baker_net.gpswaypoint.model.NavigationState
import uk.org.baker_net.gpswaypoint.service.NavigationService
import uk.org.baker_net.gpswaypoint.util.GeoUtils

/**
 * MainActivity.kt
 *
 * The single Activity of the GPS Waypoint Navigator app.
 *
 * Responsibilities:
 *   1. Request ACCESS_FINE_LOCATION (and optionally BLUETOOTH permissions).
 *   2. Bind to [NavigationService] and hand the binder reference to [NavigationViewModel].
 *   3. Observe [NavigationViewModel.navigationState] and render the UI.
 *   4. Handle toolbar menu actions (load GPX, start/stop recording).
 *   5. Shut down cleanly if location permission is denied.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        /** SharedPreferences file for tiny UI-only flags. */
        const val UI_PREFS = "ui_prefs"

        /** Set once the battery-optimisation exemption dialog has been shown. */
        const val KEY_BATTERY_PROMPT_SHOWN = "battery_prompt_shown"
    }

    // -------------------------------------------------------------------------
    // View binding & ViewModel
    // -------------------------------------------------------------------------

    private lateinit var binding: ActivityMainBinding
    private val viewModel: NavigationViewModel by viewModels()

    private lateinit var preferencesRepository: PreferencesRepository

    /**
     * Cached copy of the saved unit system, refreshed in [onResume] so a
     * change made on the preferences screen takes effect as soon as the
     * user returns without needing to restart the app.
     */
    private var currentUnits: GeoUtils.UnitSystem = GeoUtils.UnitSystem.METRIC

    // -------------------------------------------------------------------------
    // Service binding
    // -------------------------------------------------------------------------

    private var navigationService: NavigationService? = null
    private var serviceBound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val b = binder as NavigationService.NavigationBinder
            navigationService = b.getService()
            viewModel.service = navigationService
            serviceBound = true
        }
        override fun onServiceDisconnected(name: ComponentName) {
            navigationService = null
            viewModel.service = null
            serviceBound = false
        }
    }

    // -------------------------------------------------------------------------
    // Permission launchers
    // -------------------------------------------------------------------------

    /**
     * Launcher for the ACCESS_FINE_LOCATION permission request.
     * If denied the app shows a message and finishes.
     */
    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { perms ->
            val fineGranted = perms[Manifest.permission.ACCESS_FINE_LOCATION] == true
            if (!fineGranted) {
                Toast.makeText(
                    this,
                    "Location permission is required for navigation. Closing.",
                    Toast.LENGTH_LONG
                ).show()
                finish()
                return@registerForActivityResult
            }
            // Permission granted – start the service and GPS
            startNavigationService()
            // Also request BLE permissions now (non-fatal if denied)
            requestBluetoothPermissions()
        }

    /**
     * Launcher for BLE permissions (Android 12+).  Non-fatal if denied.
     */
    private val bluetoothPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { perms ->
            val anyGranted = perms.values.any { it }
            if (!anyGranted) {
                Toast.makeText(this, "Bluetooth denied – heart rate monitor unavailable", Toast.LENGTH_SHORT).show()
            }
        }

    /**
     * Launcher for the GPX file picker (SAF).
     * Selected URI is forwarded to [NavigationViewModel.loadGpxFile].
     */
    private val gpxPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let { viewModel.loadGpxFile(it) }
        }

    // -------------------------------------------------------------------------
    // Activity lifecycle
    // -------------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        preferencesRepository = PreferencesRepository(this)

        setupClickListeners()
        observeViewModel()
        checkAndRequestPermissions()
    }

    override fun onStart() {
        super.onStart()
        // Re-bind in case the activity was recreated
        if (!serviceBound) bindNavigationService()
    }

    override fun onResume() {
        super.onResume()
        // Pick up any unit-system change made on the preferences screen.
        currentUnits = preferencesRepository.getUnitSystem()
    }

    override fun onPause() {
        // Runs before the file picker or another screen causes us to unbind
        navigationService?.keepAlive()
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (serviceBound) {
            unbindService(serviceConnection)
            serviceBound = false
            // onServiceDisconnected is not called for an explicit unbind, and
            // the service may be destroyed now, so drop our references
            navigationService = null
            viewModel.service = null
        }
    }

    // -------------------------------------------------------------------------
    // Menu
    // -------------------------------------------------------------------------

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_load_gpx -> {
                gpxPickerLauncher.launch(arrayOf("*/*"))
                true
            }
            R.id.action_toggle_record -> {
                onToggleRecordingRequested()
                true
            }
            R.id.action_map -> {
                startActivity(Intent(this, MapActivity::class.java))
                true
            }
            R.id.action_status -> {
                startActivity(Intent(this, StatusActivity::class.java))
                true
            }
            R.id.action_preferences -> {
                startActivity(Intent(this, PreferencesActivity::class.java))
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    // -------------------------------------------------------------------------
    // Permissions
    // -------------------------------------------------------------------------

    /**
     * Checks current permission state and requests what is needed.
     * Starts the service immediately if location is already granted.
     *
     * Input:  none
     * Output: Permission dialogs may be shown; service started if already permitted.
     */
    private fun checkAndRequestPermissions() {
        val fineGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (fineGranted) {
            startNavigationService()
            requestBluetoothPermissions()
        } else {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    /**
     * Requests BLE permissions on Android 12+.  On older versions BLUETOOTH
     * and BLUETOOTH_ADMIN are normal permissions declared in the manifest.
     *
     * Input:  none
     * Output: Permission dialog shown on Android 12+.
     */
    private fun requestBluetoothPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bluetoothPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT
                )
            )
        }
    }

    // -------------------------------------------------------------------------
    // Service management
    // -------------------------------------------------------------------------

    /**
     * Starts the [NavigationService] and binds to it.
     *
     * A plain started service is used here rather than startForegroundService():
     * the service only promotes itself to the foreground (startForeground) when
     * tracking or recording begins, and startForegroundService() obliges it to
     * do so within about 10 seconds or the system throws
     * ForegroundServiceDidNotStartInTimeException. Starting from a visible
     * activity is always permitted, and the service later calls startForeground()
     * in response to a user action while the app is in the foreground.
     *
     * Input:  none
     * Output: Service started; [serviceConnection] callback will fire.
     */
    private fun startNavigationService() {
        val intent = Intent(this, NavigationService::class.java)
        startService(intent)
        bindNavigationService()
    }

    /**
     * Binds this activity to the running [NavigationService].
     *
     * Input:  none
     * Output: [serviceConnection.onServiceConnected] will be called.
     */
    private fun bindNavigationService() {
        val intent = Intent(this, NavigationService::class.java)
        bindService(intent, serviceConnection, BIND_AUTO_CREATE)
    }

    // -------------------------------------------------------------------------
    // Battery optimisation exemption
    // -------------------------------------------------------------------------

    /**
     * Handles a request from the user to start or stop recording. When starting,
     * first makes sure the user has been offered the battery-optimisation
     * exemption, then toggles recording as before.
     *
     * Input:  none
     * Output: Recording toggled; exemption dialog may be shown (at most once).
     */
    private fun onToggleRecordingRequested() {
        if (navigationService?.isRecording != true) {
            maybeRequestBatteryOptimisationExemption()
        }
        viewModel.toggleRecording()
    }

    /**
     * Asks the user to exempt the app from battery optimisation, so the OS is
     * much less likely to stop the recording service when the screen is off.
     * Does nothing if the app is already exempt, or if the user has already
     * been asked once (so a refusal is not nagged about on every recording).
     *
     * Input:  none
     * Output: Explanatory dialog shown, leading to the system exemption prompt.
     */
    private fun maybeRequestBatteryOptimisationExemption() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) return

        val prefs = getSharedPreferences(UI_PREFS, MODE_PRIVATE)
        if (prefs.getBoolean(KEY_BATTERY_PROMPT_SHOWN, false)) return
        prefs.edit().putBoolean(KEY_BATTERY_PROMPT_SHOWN, true).apply()

        AlertDialog.Builder(this)
            .setTitle(R.string.battery_prompt_title)
            .setMessage(R.string.battery_prompt_message)
            .setPositiveButton(R.string.battery_prompt_continue) { _, _ ->
                launchBatteryOptimisationRequest()
            }
            .setNegativeButton(R.string.battery_prompt_not_now, null)
            .show()
    }

    /**
     * Launches the system dialog asking the user to allow the app to ignore
     * battery optimisation, falling back to the general battery-optimisation
     * settings list if the direct dialog is unavailable on this device.
     *
     * Input:  none
     * Output: A system settings/dialog activity is started.
     */
    @android.annotation.SuppressLint("BatteryLife")
    private fun launchBatteryOptimisationRequest() {
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
            )
        } catch (e: ActivityNotFoundException) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e2: ActivityNotFoundException) {
                Toast.makeText(this, "Battery settings unavailable on this device", Toast.LENGTH_LONG).show()
            }
        }
    }

    // -------------------------------------------------------------------------
    // UI setup
    // -------------------------------------------------------------------------

    /**
     * Attaches click handlers for the Prev / Next waypoint buttons and the
     * record toggle button.
     *
     * Input:  none
     * Output: Button listeners installed.
     */
    private fun setupClickListeners() {
        binding.btnPrevWaypoint.setOnClickListener { viewModel.previousWaypoint() }
        binding.btnNextWaypoint.setOnClickListener { viewModel.nextWaypoint()  }
        binding.btnRecord.setOnClickListener { onToggleRecordingRequested() }
        binding.btnTrack.setOnClickListener { viewModel.toggleTrack() }
    }

    /**
     * Sets up LiveData observers that drive all UI updates.
     *
     * Input:  none
     * Output: Observers attached to [viewModel].
     */
    private fun observeViewModel() {
        viewModel.navigationState.observe(this) { state -> renderNavState(state) }
        viewModel.toastMessage.observe(this) { msg ->
            msg?.let {
                Toast.makeText(this, it, Toast.LENGTH_SHORT).show()
            }
        }
        viewModel.locationState.observe(this) { state ->
            // Update record button label
            binding.btnRecord.apply {
                text = if (state.isRecording)
                    getString(R.string.stop_recording)
                else
                    getString(R.string.start_recording)
            }
            binding.btnTrack.isEnabled      = !state.isRecording
            binding.tvAccuracy.text = when {
                !state.locationEnabled -> getString(R.string.gps_location_disabled)
                state.gpsAccuracy != null -> GeoUtils.formatDistance(state.gpsAccuracy, currentUnits)
                state.satelliteCount != null && state.satelliteCount > 0 ->
                    getString(R.string.gps_tracking_satellites, state.satelliteCount)
                else -> "--"
            }
            binding.tvElapsed.text = if (state.isTracking || state.isRecording) GeoUtils.formatDistance(state.elapsedDistanceM, currentUnits) else "--"
            binding.tvHeartRate.text = state.heartRateBpm
                ?.let { "$it bpm" }
                ?: getString(R.string.hr_not_connected)
        }
    }

    /**
     * Renders the current [NavigationState] onto all UI widgets.
     *
     * Input:  @param state The latest navigation state from the ViewModel.
     * Output: All text views, arrow view, and button labels updated.
     */
    private fun renderNavState(state: NavigationState) {
        when (state) {
            is NavigationState.NoRoute -> {
                binding.btnTrack.apply {
                    text = if (navigationService?.isTracking == true)
                        getString(R.string.stop_track)
                    else
                        getString(R.string.start_track)
                }
                binding.tvWaypointName.text    = getString(R.string.no_route_loaded)
                binding.tvDistance.text        = "--"
                binding.tvBearing.text         = "--"
                binding.tvRemain.text          = "--"
                binding.tvWaypointCounter.text = "- / -"
                binding.arrowView.arrowRotationDeg = 0f
                binding.arrowView.hasValidFix  = false
            }

            is NavigationState.Navigating -> {
                val wp = state.currentWaypoint
                binding.btnTrack.text = getString(R.string.stop_nav)
                binding.tvWaypointName.text = wp.name
                binding.tvDistance.text     = GeoUtils.formatDistance(state.distanceToTarget, currentUnits)
                binding.tvBearing.text      = GeoUtils.formatBearing(state.bearingToTarget)
                binding.tvRemain.text       = GeoUtils.formatDistance(state.distanceToTarget +
                        state.currentWaypoint.distanceRemain, currentUnits)
                binding.tvWaypointCounter.text =
                    "${state.currentIndex + 1} / ${state.waypoints.size}"


                binding.arrowView.arrowRotationDeg = state.arrowRotation
                binding.arrowView.hasValidFix      = true
                navigationService?.let { binding.btnTrack.isEnabled = !it.isRecording }
            }
        }
    }
}
