package com.recordcollection.app.usb

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import timber.log.Timber
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** In-app event log for the exclusive USB path (shown in Now Playing diagnostics). */
object UsbLog {
    private val fmt = ThreadLocal.withInitial { SimpleDateFormat("HH:mm:ss", Locale.US) }
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    fun log(msg: String) {
        Timber.tag("[UsbDac]").i(msg)
        val line = "${fmt.get()!!.format(Date())} $msg"
        _lines.update { (it + line).takeLast(40) }
    }
}
