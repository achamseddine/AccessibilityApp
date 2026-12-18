package org.signview.tv

import android.app.Application

class SignViewApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Problems.install(this)
    }
}
