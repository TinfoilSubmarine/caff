package cc.goll.caff


import android.content.Intent

import android.graphics.drawable.Icon

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager

import java.util.TreeSet

import cc.goll.caff.utils.HumanReadableTime


// How often the subtitle (remaining time) is refreshed while caffeine is on
private const val TICK_MS: Long = 900


class CaffeineTileService : TileService() {
    private var listening: Boolean = false

    // Cached by @fun onStartListening; querying the package manager on every tap
    // is avoidable IPC in the tap path
    private var batteryOptimizations: Boolean = false

    // Duration requested while @class CaffeineService was still starting up, so
    // that a second tap in that window advances instead of repeating
    private var requested: Int? = null

    private val durations: TreeSet<Int> by lazy {
        CaffeineDurations.get(this)
    }

    private val iconActive: Icon by lazy {
        Icon.createWithResource(this, R.drawable.local_cafe_filled)
    }

    private val iconInactive: Icon by lazy {
        Icon.createWithResource(this, R.drawable.local_cafe_outline)
    }

    // @class TileService callbacks and @class Tile are main-thread objects,
    // so all updates go through a main-thread @class Handler
    private val handler = Handler(Looper.getMainLooper())

    private val tick = Runnable { render() }


    // Whether Android is optimizing battery usage for the app, in which case
    // we can't start @class CaffeineService
    private fun batteryOptimized(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as PowerManager

        return !pm.isIgnoringBatteryOptimizations(BuildConfig.APPLICATION_ID)
    }

    // The duration caffeine is (or is about to be) active for,
    // @val null if caffeine is off
    private fun duration(): Int? =
        CaffeineService.current?.acquiredFor ?: requested

    private fun elapsed(): Int =
        CaffeineService.current?.elapsed ?: 0

    // The duration a tap should switch to, or @val null to turn caffeine off
    private fun nextDuration(current: Int?): Int? {
        if (durations.isEmpty())
            return null

        if (current == null)
            return durations.first()

        return durations.tailSet(current, false).firstOrNull()
    }


    private fun showActive(remaining: HumanReadableTime?) {
        if (!listening)
            return

        qsTile.state = Tile.STATE_ACTIVE
        qsTile.icon = iconActive

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            qsTile.subtitle = remaining?.toString() ?: getString(R.string.qs_tile_infinite)

        qsTile.updateTile()

        // Make sure only one refresh loop is ever running. Indefinite caffeine
        // has no remaining time, so it needs no refresh at all.
        handler.removeCallbacks(tick)
        if (remaining != null)
            handler.postDelayed(tick, TICK_MS)
    }

    private fun showInactive() {
        handler.removeCallbacks(tick)

        if (!listening)
            return

        qsTile.state = Tile.STATE_INACTIVE
        qsTile.icon = iconInactive

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            qsTile.subtitle = getString(R.string.qs_tile_off)

        qsTile.updateTile()
    }

    // Only used when caffeine really can't be toggled, i.e. when battery
    // optimizations prevent us from starting @class CaffeineService
    private fun showUnavailable() {
        handler.removeCallbacks(tick)

        qsTile.state = Tile.STATE_UNAVAILABLE

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            qsTile.subtitle = getString(R.string.qs_tile_battery_optimized)

        qsTile.updateTile()
    }

    private fun render() {
        val duration = duration()

        if (duration == null) {
            showInactive()
            return
        }

        showActive(
            if (duration == Int.MAX_VALUE) null
            else HumanReadableTime((duration - elapsed()).coerceAtLeast(0))
        )
    }


    override fun onTileAdded() {
        super.onTileAdded()

        qsTile.label = getString(R.string.qs_tile_label)
        qsTile.updateTile()
    }

    override fun onTileRemoved() {
        listening = false

        handler.removeCallbacks(tick)
        CaffeineService.onStateChanged = null

        super.onTileRemoved()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        CaffeineService.onStateChanged = null

        super.onDestroy()
    }


    override fun onStartListening() {
        super.onStartListening()

        listening = true

        batteryOptimizations = batteryOptimized()

        if (batteryOptimizations) {
            showUnavailable()
            return
        }

        // Read the durations now so that the first tap doesn't have to
        CaffeineDurations.get(this)

        // The service is authoritative whenever it has an instance
        requested = CaffeineService.current?.acquiredFor

        CaffeineService.onStateChanged = {
            requested = CaffeineService.current?.acquiredFor
            render()
        }

        render()
    }

    override fun onStopListening() {
        listening = false

        handler.removeCallbacks(tick)
        CaffeineService.onStateChanged = null

        super.onStopListening()
    }


    override fun onClick() {
        super.onClick()

        if (batteryOptimizations) {
            showUnavailable()
            return
        }

        val next = nextDuration(duration())

        val intent = Intent(this, CaffeineService::class.java).putExtra(
            CaffeineService.EXTRA_DURATION,
            next ?: CaffeineService.DURATION_OFF
        )

        try {
            startService(intent)
        } catch (e: IllegalStateException) {
            // Background start restrictions: the tap can't be honored, so don't
            // pretend that it was
            return
        }

        requested = next

        if (next == null) {
            showInactive()
        } else {
            showActive(
                if (next == Int.MAX_VALUE) null
                else HumanReadableTime(next)
            )
        }
    }
}
