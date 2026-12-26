package uk.org.baker_net.gpswaypoint.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import uk.org.baker_net.gpswaypoint.R
import uk.org.baker_net.gpswaypoint.data.PreferencesRepository
import uk.org.baker_net.gpswaypoint.databinding.ActivityStatusBinding
import uk.org.baker_net.gpswaypoint.service.NavigationService
import uk.org.baker_net.gpswaypoint.util.GeoUtils
import java.util.Locale

/**
 * Read-only status screen: heart-rate monitor, position, average speed and
 * average/peak heart rate.  Polls [NavigationService] once a second and never
 * starts or stops anything.
 */
class StatusActivity : AppCompatActivity() {

    private lateinit var binding: ActivityStatusBinding
    private lateinit var preferencesRepository: PreferencesRepository
    private var units = GeoUtils.UnitSystem.METRIC

    private var navigationService: NavigationService? = null
    private var serviceBound = false
    private val handler = Handler(Looper.getMainLooper())

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            navigationService = (binder as NavigationService.NavigationBinder).getService()
            navigationService?.refreshHrBattery()
            render()
        }
        override fun onServiceDisconnected(name: ComponentName) {
            navigationService = null
        }
    }

    private val refreshRunnable = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityStatusBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbarStatus)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        preferencesRepository = PreferencesRepository(this)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onStart() {
        super.onStart()
        serviceBound = bindService(
            Intent(this, NavigationService::class.java),
            serviceConnection,
            Context.BIND_AUTO_CREATE
        )
    }

    override fun onResume() {
        super.onResume()
        units = preferencesRepository.getUnitSystem()
        handler.post(refreshRunnable)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refreshRunnable)
    }

    override fun onStop() {
        super.onStop()
        if (serviceBound) {
            unbindService(serviceConnection)
            serviceBound = false
        }
    }

    private fun render() {
        val svc = navigationService ?: return
        val none = getString(R.string.status_no_value)

        val connected = svc.hrConnected
        binding.tvStatusHrName.text =
            if (connected) svc.hrMonitorName?.ifBlank { null } ?: getString(R.string.status_unnamed_monitor)
            else getString(R.string.status_not_connected)
        binding.tvStatusBattery.text =
            svc.hrBatteryLevel?.takeIf { connected }?.let { "$it%" } ?: none

        val loc = svc.lastLocation
        binding.tvStatusLatitude.text = loc?.let { "%.6f".format(Locale.US, it.latitude) } ?: none
        binding.tvStatusLongitude.text = loc?.let { "%.6f".format(Locale.US, it.longitude) } ?: none

        binding.tvStatusAvgSpeed.text =
            svc.averageSpeedMps?.let { GeoUtils.formatSpeed(it, units) } ?: none
        binding.tvStatusAvgHr.text = svc.averageHeartRate?.let { "$it bpm" } ?: none
        binding.tvStatusPeakHr.text = svc.peakHeartRate?.let { "$it bpm" } ?: none
    }
}
