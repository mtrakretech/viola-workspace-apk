package com.violakrd.workspace

import android.os.Bundle
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 26 December 2026: a page state of 523,860 bytes closed the app when it was left. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PageStateTest {
    private fun state(size: Int) = Bundle().apply { putByteArray("WEBVIEW_CHROMIUM_STATE", ByteArray(size)) }

    @Test fun tooBigIsLeftOut() = assertFalse(MainActivity.fitsState(state(523_860)))
    @Test fun normalIsKept() = assertTrue(MainActivity.fitsState(state(20_000)))
}
