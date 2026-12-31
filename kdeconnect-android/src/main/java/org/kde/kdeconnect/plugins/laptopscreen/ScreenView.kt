/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.plugins.laptopscreen

import android.annotation.SuppressLint
import android.content.Context
import android.text.InputType
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import org.kde.kdeconnect_tp.R

/** The laptop's picture, and the fingers and keys on it. */
@SuppressLint("ViewConstructor")
class ScreenView(context: Context, after: (ms: Long, action: () -> Unit) -> (() -> Unit)) : FrameLayout(context), SurfaceHolder.Callback {
    private val density = resources.displayMetrics.density
    private val view = Viewport()
    private val picture = SurfaceView(context)
    private val pointer = ImageView(context).apply {
        setImageResource(R.drawable.riu_pointer)
        visibility = GONE
    }

    /** Passes on to whichever connection is there, and nothing while only looking. */
    private val out = object : LaptopInput {
        private val to get() = connection.takeUnless { onlyLook }
        override fun touch(what: Int, finger: Int, x: Int, y: Int) { to?.touch(what, finger, x, y) }
        override fun mouse(flags: Int, x: Int, y: Int) { to?.mouse(flags, x, y) }
        override fun key(scancode: Int, down: Boolean) { to?.key(scancode, down) }
        override fun unicode(char: Char, down: Boolean) { to?.unicode(char, down) }
    }
    private val touch = TouchGestures(view, out, density, after)
    private val pointing = PointerGestures(view, out, density, after)
    private var gestures: Gestures = touch
    private var covered = 0

    val typing = Typing(out)

    /** Whether the picture leaves no room for the buttons, once it changed */
    var onCrowded: (crowded: Boolean) -> Unit = {}

    var connection: RdpConnection? = null
        set(value) {
            if (field === value) return
            field?.onSize = { _, _ -> }
            field?.show(null)
            field = value
            typing.clear()
            // What the keyboard composes now never arrived there
            context.getSystemService(InputMethodManager::class.java).restartInput(this)
            value?.show(picture.holder.surface.takeIf { it.isValid })
            value?.onSize = { width, height ->
                view.setPicture(width, height)
                pointing.centre()
                resize()
            }
        }

    var onlyLook = false
        set(value) {
            if (value) release() // while it still gets through
            field = value
            place()
        }

    var asTouchpad = false
        set(value) {
            if (field == value) return
            release()
            field = value
            gestures = if (value) pointing else touch
            place()
        }

    init {
        setBackgroundColor(0xFF0E0F0D.toInt())
        isFocusable = true
        isFocusableInTouchMode = true
        picture.pivotX = 0f
        picture.pivotY = 0f
        picture.holder.addCallback(this)
        addView(picture, LayoutParams(0, 0))
        val size = (22 * density).toInt()
        addView(pointer, LayoutParams(size, size))
        touch.onViewChanged = ::place
        pointing.onViewChanged = ::place
        pointing.onHold = { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
    }

    /** Lets go of every finger, button and key on the laptop. */
    fun release() {
        gestures.release()
        typing.clear()
    }

    /** [covered] is how much of the lower edge is under the keyboard and the keys above it. */
    fun setCovered(covered: Int) {
        if (covered == this.covered) return
        this.covered = covered
        view.setView(width, height, covered)
        reveal()
        place()
    }

    /** Keeps in sight what is being typed into. */
    private fun reveal() {
        if (covered == 0) return
        if (asTouchpad) view.reveal(pointing.pointerX, pointing.pointerY, 48 * density)
        else touch.last?.let { (x, y) -> view.reveal(x.toFloat(), y.toFloat(), 48 * density) }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        view.setView(w, h, covered)
        reveal()
        post(::resize) // a layout pass is running
    }

    private fun resize() {
        val base = view.scale / view.zoom
        val width = (view.pictureWidth * base).toInt()
        val height = (view.pictureHeight * base).toInt()
        if (picture.layoutParams.width != width || picture.layoutParams.height != height) {
            picture.layoutParams = LayoutParams(width, height)
        }
        place()
    }

    private fun place() {
        picture.scaleX = view.zoom
        picture.scaleY = view.zoom
        picture.translationX = view.left
        picture.translationY = view.top
        pointer.visibility = if (asTouchpad && !onlyLook && view.pictureWidth > 0) VISIBLE else GONE
        // Its tip is a sixth of the way in
        pointer.translationX = view.left + pointing.pointerX * view.scale - pointer.width / 6f
        pointer.translationY = view.top + pointing.pointerY * view.scale - pointer.height / 6f
        val room = 72 * density
        onCrowded(if (width > height) width - (view.left + view.pictureWidth * view.scale) < room else height - covered - (view.top + view.pictureHeight * view.scale) < room)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        connection?.show(holder.surface)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        connection?.show(null)
    }

    @SuppressLint("ClickableViewAccessibility") // a click here is a click on the laptop
    override fun onTouchEvent(event: MotionEvent): Boolean {
        fun fingers(history: Int = -1) = List(event.pointerCount) {
            if (history < 0) Finger(event.getPointerId(it), event.getX(it), event.getY(it))
            else Finger(event.getPointerId(it), event.getHistoricalX(it, history), event.getHistoricalY(it, history))
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) requestUnbufferedDispatch(event)
                gestures.down(fingers(), event.actionIndex, event.eventTime)
            }
            MotionEvent.ACTION_MOVE -> gestures.move(fingers(), event.eventTime)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> gestures.up(fingers(), event.actionIndex, event.eventTime)
            MotionEvent.ACTION_CANCEL -> gestures.release()
        }
        return true
    }

    // Keyboard

    fun showKeyboard(show: Boolean) {
        val keyboards = context.getSystemService(InputMethodManager::class.java)
        if (show) {
            requestFocus()
            keyboards.showSoftInput(this, 0)
        } else {
            keyboards.hideSoftInputFromWindow(windowToken, 0)
        }
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(info: EditorInfo): InputConnection {
        // Looks like a password field, so that keyboards send plain letters and learn nothing
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        info.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE
        return Keyboard(this, typing)
    }

    /** Keys of a real keyboard, and the few that phone keyboards send as keys */
    override fun onKeyDown(code: Int, event: KeyEvent): Boolean = typing.press(event) || super.onKeyDown(code, event)

    private class Keyboard(view: View, private val typing: Typing) : BaseInputConnection(view, false) {
        private var composing: CharSequence = ""

        override fun setComposingText(text: CharSequence, position: Int): Boolean {
            typing.replace(composing, text)
            composing = text.toString()
            return true
        }

        override fun commitText(text: CharSequence, position: Int): Boolean {
            typing.replace(composing, text)
            composing = ""
            return true
        }

        override fun finishComposingText(): Boolean {
            composing = ""
            return true
        }

        override fun deleteSurroundingText(before: Int, after: Int): Boolean {
            repeat(before) { typing.tap(Key.BACKSPACE) }
            repeat(after) { typing.tap(Key.DELETE) }
            return true
        }

        override fun performEditorAction(action: Int): Boolean {
            typing.tap(Key.ENTER)
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN) typing.press(event)
            return true
        }
    }
}

/** Returns whether it is a key for the laptop. The phone keeps the ones for volume, back and such. */
fun Typing.press(event: KeyEvent): Boolean {
    val held = buildSet {
        if (event.isCtrlPressed) add(Modifier.CTRL)
        if (event.isAltPressed) add(Modifier.ALT)
        if (event.isMetaPressed) add(Modifier.SUPER)
        if (event.isShiftPressed) add(Modifier.SHIFT)
    }
    val key = when (event.keyCode) {
        KeyEvent.KEYCODE_ESCAPE -> Key.ESC
        KeyEvent.KEYCODE_TAB -> Key.TAB
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Key.ENTER
        KeyEvent.KEYCODE_DEL -> Key.BACKSPACE
        KeyEvent.KEYCODE_FORWARD_DEL -> Key.DELETE
        KeyEvent.KEYCODE_DPAD_LEFT -> Key.LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> Key.RIGHT
        KeyEvent.KEYCODE_DPAD_UP -> Key.UP
        KeyEvent.KEYCODE_DPAD_DOWN -> Key.DOWN
        KeyEvent.KEYCODE_MOVE_HOME -> Key.HOME
        KeyEvent.KEYCODE_MOVE_END -> Key.END
        KeyEvent.KEYCODE_PAGE_UP -> Key.PAGE_UP
        KeyEvent.KEYCODE_PAGE_DOWN -> Key.PAGE_DOWN
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> Key.entries[Key.F1.ordinal + event.keyCode - KeyEvent.KEYCODE_F1]
        else -> null
    }
    if (key != null) {
        tap(key, held)
        return true
    }
    val shortcut = held - Modifier.SHIFT
    val char = event.getUnicodeChar(if (shortcut.isEmpty()) event.metaState else event.metaState and KeyEvent.META_SHIFT_MASK)
    if (char <= 0 || char > 0xFFFF) return false
    text(char.toChar().toString(), shortcut)
    return true
}
