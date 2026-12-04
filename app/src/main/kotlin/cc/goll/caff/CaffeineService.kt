package cc.goll.caff


import android.app.Service

import android.content.Context
import android.content.Intent

import android.os.CountDownTimer
import android.os.IBinder
import android.os.PowerManager


// Amount of milliseconds in a second
private const val S_TO_MS: Long = 1000

// @val EXTRA_DURATION value of a start that requests no state change
private const val DURATION_UNCHANGED: Int = -1


// Owns the caffeine wake lock and its timeout timer.
//
// @class CaffeineTileService runs in the same process and reaches this service
// through @val current instead of binding to it: a binder connection put an IPC
// round trip (and a connection race) in front of every tap, which made the tile
// feel laggy and lose taps.
class CaffeineService : Service() {
    companion object {
        // The live instance of this service, if any
        @Volatile
        var current: CaffeineService? = null
            private set

        // Invoked on the main thread after the state changes, so that
        // @class CaffeineTileService can redraw without polling
        @Volatile
        var onStateChanged: (() -> Unit)? = null

        // Extra carrying the requested duration in seconds,
        // or @val DURATION_OFF to release the wake lock
        const val EXTRA_DURATION: String = "cc.goll.caff.DURATION"

        // @val EXTRA_DURATION value that turns caffeine off
        const val DURATION_OFF: Int = -2
    }


    private lateinit var wakeLock: PowerManager.WakeLock
    private var timer: CountDownTimer? = null

    // How much time has elapsed since the wake lock was acquired
    var elapsed: Int = 0
        private set

    // For how long the current wake lock was acquired originally:
    // @val null if there is no wake lock being held;
    // @val Int.MAX_VALUE if the wake lock was acquired indefinitely
    var acquiredFor: Int? = null
        private set


    override fun onCreate() {
        super.onCreate()

        @Suppress("DEPRECATION")
        wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
            "cc.goll.caff:caffeine"
        )

        wakeLock.setReferenceCounted(false)

        current = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val requested = intent?.getIntExtra(EXTRA_DURATION, DURATION_UNCHANGED)
            ?: DURATION_UNCHANGED

        when (requested) {
            DURATION_UNCHANGED -> Unit
            DURATION_OFF -> setDuration(null)
            else -> setDuration(requested)
        }

        // The tile redraws from our state, so it never has to guess
        onStateChanged?.invoke()

        // A start that requested nothing (e.g. a restart) leaves us with no
        // reason to keep running
        stopIfIdle()

        return START_NOT_STICKY
    }

    // Nobody binds to this service; @class CaffeineTileService uses @val current
    override fun onBind(intent: Intent): IBinder? = null

    override fun onDestroy() {
        timer?.cancel()
        timer = null

        elapsed = 0
        acquiredFor = null

        if (::wakeLock.isInitialized && wakeLock.isHeld)
            wakeLock.release()

        current = null

        super.onDestroy()

        // The wake lock died with us, so tell the tile that caffeine is off
        onStateChanged?.invoke()
    }


    // Sets the wake lock to @param duration seconds,
    // or releases it if @param is @val null
    private fun setDuration(duration: Int?) {
        if (duration == null) {
            releaseWakeLock()
            stopIfIdle()

            return
        }

        if (duration == acquiredFor)
            return

        releaseWakeLock()
        acquireWakeLockFor(duration)
    }

    // Acquire a wake lock for @param duration seconds.
    //
    // If @param duration is @val Int.MAX_VALUE, acquires a wake
    // lock indefinitely (until it is released)
    private fun acquireWakeLockFor(duration: Int): Boolean {
        if (wakeLock.isHeld)
            return false

        // Add a grace period of 1s so the user can read the duration shown initially
        var grace = 0

        elapsed = 0
        acquiredFor = duration

        wakeLock.acquire()

        timer = when (duration) {
            Int.MAX_VALUE -> null
            else -> object : CountDownTimer(duration * S_TO_MS, S_TO_MS) {
                override fun onTick(remaining: Long) {
                    if (grace > 0)
                        elapsed++

                    grace = 1
                }

                override fun onFinish() {
                    releaseWakeLock()
                    stopIfIdle()

                    onStateChanged?.invoke()
                }
            }.start()
        }

        return true
    }

    private fun releaseWakeLock() {
        elapsed = 0
        acquiredFor = null

        timer?.cancel()
        timer = null

        // Releasing a wake lock that isn't held throws
        if (::wakeLock.isInitialized && wakeLock.isHeld)
            wakeLock.release()
    }

    // Stops the service if it isn't holding the wake lock, so that we don't sit
    // in the background doing nothing
    private fun stopIfIdle() {
        if (acquiredFor == null && current != null)
            stopSelf()
    }
}
