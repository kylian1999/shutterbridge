package io.github.kylian1999.shutterbridge

import android.app.Application
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        io.github.kylian1999.shutterbridge.data.DiagLog.init(this)
        io.github.kylian1999.shutterbridge.geo.RemoteNotification.follow(this)
    }

    companion object {
        lateinit var instance: App
            private set
    }
}

/** A translated text from anywhere in the app (English by default, Dutch on Dutch phones). */
fun tr(@StringRes id: Int, vararg args: Any): String = App.instance.getString(id, *args)

/** A translated text that depends on a count, such as "1 file" / "3 files". */
fun trp(@PluralsRes id: Int, count: Int, vararg args: Any): String =
    App.instance.resources.getQuantityString(id, count, *(if (args.isEmpty()) arrayOf<Any>(count) else args))
