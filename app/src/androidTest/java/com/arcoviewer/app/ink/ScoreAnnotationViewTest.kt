package com.arcoviewer.app.ink

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.arcoviewer.app.MainActivity
import com.arcoviewer.app.pdf.PageDimensions
import com.arcoviewer.app.pdf.PagesPerView
import com.arcoviewer.app.pdf.ReadingMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScoreAnnotationViewTest {
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var view: ScoreAnnotationView
    private val drawn = mutableListOf<Pair<String, ArcoStroke>>()
    private var downTime = 0L

    @Before
    fun openScore() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { activity ->
            view = ScoreAnnotationView(activity)
            view.onStrokeDrawn = { documentKey, _, stroke -> drawn += documentKey to stroke.data }
            activity.setContentView(view)
            show("doc")
        }
        Thread.sleep(1_500)
    }

    @After
    fun close() = scenario.close()

    @Test
    fun strokesKeepBeingSavedAfterTheSystemCancelsAGesture() {
        draw(y = 300f)
        assertEquals(1, drawn.size)

        // Compose forwards every system cancel as this bare event, without a stylus tool type.
        send(MotionEvent.ACTION_DOWN, pen(900f, 500f))
        send(MotionEvent.ACTION_MOVE, pen(1000f, 520f))
        scenario.onActivity {
            val now = SystemClock.uptimeMillis()
            view.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0))
        }
        assertEquals("ink drawn before the cancel is kept", 2, drawn.size)

        draw(y = 700f)
        draw(y = 900f)
        assertEquals(4, drawn.size)
    }

    @Test
    fun penDrawsWhileThePalmRestsOnTheScreen() {
        val palm = Pointer(0, 300f, 1000f, MotionEvent.TOOL_TYPE_FINGER)
        send(MotionEvent.ACTION_DOWN, palm)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), palm, pen(900f, 500f, id = 1))
        for (i in 1..5) send(MotionEvent.ACTION_MOVE, palm, pen(900f + i * 20f, 500f, id = 1))
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), palm, pen(1000f, 500f, id = 1))
        send(MotionEvent.ACTION_UP, palm)

        val points = drawn.single().second.points
        assertEquals(6, points.size)
        assertTrue("follows the pen, not the palm", points.zipWithNext().all { (a, b) -> b.x > a.x && a.y == b.y })
    }

    @Test
    fun changingScoreWithThePenDownKeepsTheStrokeInItsOwnScore() {
        send(MotionEvent.ACTION_DOWN, pen(900f, 500f))
        send(MotionEvent.ACTION_MOVE, pen(1000f, 520f))
        scenario.onActivity { show("other") }
        send(MotionEvent.ACTION_MOVE, pen(1100f, 540f))
        send(MotionEvent.ACTION_UP, pen(1100f, 540f))
        draw(y = 700f)

        assertEquals(listOf("doc", "other"), drawn.map { it.first })
    }

    private fun show(documentKey: String) = view.updateState(
        documentKey, ReadingMode.SINGLE_PAGE, PagesPerView.ONE, 1, 0, listOf(PageDimensions(1000, 1414)), 0,
        emptyMap(), emptyMap(), emptyMap(), InkToolState(), false,
    )

    private class Pointer(val id: Int, val x: Float, val y: Float, val tool: Int)

    private fun pen(x: Float, y: Float, id: Int = 0) = Pointer(id, x, y, MotionEvent.TOOL_TYPE_STYLUS)

    private fun draw(y: Float) {
        send(MotionEvent.ACTION_DOWN, pen(900f, y))
        for (i in 1..8) send(MotionEvent.ACTION_MOVE, pen(900f + i * 25f, y - i * 3f))
        send(MotionEvent.ACTION_UP, pen(1110f, y))
    }

    private fun send(action: Int, vararg pointers: Pointer) {
        Thread.sleep(12)
        scenario.onActivity {
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) downTime = now
            val event = MotionEvent.obtain(
                downTime, now, action, pointers.size,
                Array(pointers.size) { i ->
                    MotionEvent.PointerProperties().apply { id = pointers[i].id; toolType = pointers[i].tool }
                },
                Array(pointers.size) { i ->
                    MotionEvent.PointerCoords().apply { x = pointers[i].x; y = pointers[i].y; pressure = 0.6f; size = 1f }
                },
                0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_STYLUS, 0,
            )
            view.dispatchTouchEvent(event)
            event.recycle()
        }
    }
}
