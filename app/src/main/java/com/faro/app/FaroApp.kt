package com.faro.app

import android.app.Application
import com.faro.app.data.FaroRepository
import com.faro.app.service.FaroService

class FaroApp : Application() {
    override fun onCreate() {
        super.onCreate()
        FaroRepository.get(this)
        FaroService.createChannels(this)
    }
}
