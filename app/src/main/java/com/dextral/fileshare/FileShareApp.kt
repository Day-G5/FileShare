package com.dextral.fileshare

import android.app.Application

class FileShareApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        com.dextral.fileshare.transfer.net.ConnectLog.init(this)
        container = AppContainer(this)
    }
}
