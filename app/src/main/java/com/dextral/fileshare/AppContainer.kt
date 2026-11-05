package com.dextral.fileshare

import android.content.Context
import com.dextral.fileshare.ads.AdsManager
import com.dextral.fileshare.billing.BillingManager
import com.dextral.fileshare.data.AppDatabase
import com.dextral.fileshare.data.HistoryRepository
import com.dextral.fileshare.transfer.session.HistorySink
import com.dextral.fileshare.transfer.session.TransferSessionManager

/** Manual DI container, created once in [FileShareApp]. */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: AppDatabase by lazy { AppDatabase.create(appContext) }
    val historyRepository: HistoryRepository by lazy { HistoryRepository(database.historyDao()) }

    var historySink: HistorySink = HistorySink { historyRepository.record(it) }

    val sessionManager: TransferSessionManager = TransferSessionManager(appContext) { historySink }

    val mediaRepository by lazy { com.dextral.fileshare.media.MediaRepository(appContext) }
    val folderRepository by lazy { com.dextral.fileshare.media.FolderRepository(appContext) }
    val thumbnails by lazy { com.dextral.fileshare.media.ThumbnailLoader(appContext) }

    val billingManager: BillingManager by lazy { BillingManager(appContext) }
    val adsManager: AdsManager by lazy { AdsManager(appContext) { billingManager.adsRemoved.value } }
}
