package com.smartsentinel.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

const val PACKAGE = "com.smartsentinel"

private fun text(vararg words: String) = By.text(Pattern.compile(words.joinToString("|") { Pattern.quote(it) }))

/** On a phone that has never paired, switch on demo mode so every screen has data. */
fun MacrobenchmarkScope.startInDemo() {
    pressHome()
    startActivityAndWait()
    device.findObject(text("Try demo", "ลองโหมดตัวอย่าง"))?.click()
    device.wait(Until.hasObject(text("Humidity", "ความชื้น")), 10_000)
}

/** The journeys people use most: scroll Home, open a reading, switch tabs. */
fun MacrobenchmarkScope.mainJourney() {
    val list = device.findObject(By.scrollable(true)) ?: return
    list.setGestureMargin(device.displayWidth / 5)
    list.fling(Direction.DOWN)
    device.waitForIdle()
    list.fling(Direction.UP)
    device.waitForIdle()
    device.findObject(text("Humidity", "ความชื้น"))?.click()
    device.wait(Until.hasObject(text("7 days", "7 วัน")), 5_000)
    device.findObject(text("7 days", "7 วัน"))?.click()
    device.waitForIdle()
    device.pressBack()
    device.waitForIdle()
    device.findObject(text("Activity", "กิจกรรม"))?.click()
    device.waitForIdle()
    device.findObject(text("Settings", "ตั้งค่า"))?.click()
    device.waitForIdle()
    device.findObject(text("Home", "หน้าหลัก"))?.click()
    device.waitForIdle()
}
