package com.arcoviewer.app.util

import java.time.LocalTime
import java.time.format.DateTimeFormatter

actual object ArcoLog {
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    actual fun d(tag: String, message: String) {
        println("${LocalTime.now().format(timeFmt)} D/$tag: $message")
    }

    actual fun w(tag: String, message: String) {
        System.err.println("${LocalTime.now().format(timeFmt)} W/$tag: $message")
    }

    actual fun e(tag: String, message: String, throwable: Throwable?) {
        System.err.println("${LocalTime.now().format(timeFmt)} E/$tag: $message")
        throwable?.printStackTrace(System.err)
    }
}
