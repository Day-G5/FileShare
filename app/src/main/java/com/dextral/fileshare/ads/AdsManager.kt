package com.dextral.fileshare.ads

import android.app.Activity
import android.content.Context
import android.util.Log
import com.dextral.fileshare.BuildConfig
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.ump.ConsentDebugSettings
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Frequency cap for interstitials: not before the user's 2nd completed transfer ever,
 * and at most once per [minIntervalMs].
 */
class InterstitialPolicy(
    private val minCompletedTransfers: Int = 2,
    private val minIntervalMs: Long = 3 * 60_000L,
) {
    fun canShow(completedTransfers: Int, lastShownMs: Long, nowMs: Long): Boolean =
        completedTransfers >= minCompletedTransfers && (lastShownMs == 0L || nowMs - lastShownMs >= minIntervalMs)
}

/**
 * Consent (UMP), AdMob initialisation and the interstitial. Does nothing while ads are removed.
 *
 * Testing consent in the EU: put your device's hashed id (logcat prints
 * "addTestDeviceHashedId(...)" when the consent SDK runs) into [debugTestDeviceId] in a DEBUG build only.
 * Test ad units are already configured for debug builds in build.gradle.kts.
 */
class AdsManager(
    context: Context,
    private val adsRemoved: () -> Boolean,
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("ads", Context.MODE_PRIVATE)
    private val policy = InterstitialPolicy()
    private val initStarted = AtomicBoolean(false)

    private val _ready = MutableStateFlow(false)

    /** True once consent allows ad requests and MobileAds is initialised. */
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    private var interstitial: InterstitialAd? = null
    private var loading = false

    /** Debug-only: hashed id of a test device for forcing the consent form. Leave null in release. */
    private val debugTestDeviceId: String? = null

    /** Call from MainActivity.onCreate. Gathers consent, then initialises ads. */
    fun start(activity: Activity) {
        val params = ConsentRequestParameters.Builder().apply {
            val testId = debugTestDeviceId
            if (BuildConfig.DEBUG && testId != null) {
                setConsentDebugSettings(ConsentDebugSettings.Builder(appContext).addTestDeviceHashedId(testId).build())
            }
        }.build()
        val info = UserMessagingPlatform.getConsentInformation(appContext)
        info.requestConsentInfoUpdate(
            activity, params,
            {
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { error ->
                    if (error != null) Log.w(TAG, "consent form: ${error.message}")
                    if (info.canRequestAds()) initialize()
                }
            },
            { error ->
                Log.w(TAG, "consent update: ${error.message}")
                if (info.canRequestAds()) initialize()
            },
        )
        // Consent gathered in an earlier session allows immediate init.
        if (info.canRequestAds()) initialize()
    }

    private fun initialize() {
        if (!initStarted.compareAndSet(false, true)) return
        Thread {
            MobileAds.initialize(appContext) {
                _ready.value = true
                if (!adsRemoved()) loadInterstitial()
            }
        }.start()
    }

    private fun loadInterstitial() {
        if (!_ready.value || loading || interstitial != null || adsRemoved()) return
        loading = true
        InterstitialAd.load(
            appContext, BuildConfig.AD_INTERSTITIAL_ID, AdRequest.Builder().build(),
            object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(ad: InterstitialAd) {
                    loading = false
                    interstitial = ad
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    loading = false
                    interstitial = null
                }
            },
        )
    }

    /**
     * Call (main thread) when a session transitions into COMPLETED. [isSessionActive] is re-checked right
     * before showing so an ad is never shown while a new transfer is running.
     */
    fun onTransferCompleted(activity: Activity, sessionKey: Long, isSessionActive: () -> Boolean) {
        // Activity recreation (rotation) re-observes the same COMPLETED state; count each session once.
        if (prefs.getLong(KEY_LAST_SESSION, -1L) == sessionKey) return
        prefs.edit().putLong(KEY_LAST_SESSION, sessionKey).apply()
        val completed = prefs.getInt(KEY_COMPLETED, 0) + 1
        prefs.edit().putInt(KEY_COMPLETED, completed).apply()
        if (adsRemoved()) return
        val ad = interstitial
        if (ad == null) {
            loadInterstitial()
            return
        }
        val now = System.currentTimeMillis()
        if (isSessionActive() || !policy.canShow(completed, prefs.getLong(KEY_LAST_SHOWN, 0L), now)) return
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                loadInterstitial()
            }

            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                loadInterstitial()
            }
        }
        prefs.edit().putLong(KEY_LAST_SHOWN, now).apply()
        interstitial = null
        ad.show(activity)
    }

    private companion object {
        const val TAG = "AdsManager"
        const val KEY_COMPLETED = "completed_transfers"
        const val KEY_LAST_SHOWN = "last_interstitial_ms"
        const val KEY_LAST_SESSION = "last_completed_session"
    }
}
