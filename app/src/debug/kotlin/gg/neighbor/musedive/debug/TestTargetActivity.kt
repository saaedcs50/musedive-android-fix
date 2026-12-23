// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.debug

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * A plain screen for the emulator tests (debug builds only): a button, a text field that sends on Enter, a
 * password field, a checkbox and a long list. Plain Views, so the test exercises the classic accessibility tree.
 */
class TestTargetActivity : Activity() {
    var presses = 0
        private set
    lateinit var field: EditText
        private set
    lateinit var password: EditText
        private set
    lateinit var status: TextView
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 6, pad, pad)
        }
        column.addView(TextView(this).apply { text = TITLE; textSize = 22f })
        status = TextView(this).apply { text = "Pressed 0" }
        column.addView(status)
        column.addView(Button(this).apply {
            text = "Press me"
            setOnClickListener {
                presses++
                status.text = "Pressed $presses"
            }
        })
        field = EditText(this).apply {
            hint = "Type here"
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, _, _ ->
                status.text = "Sent: $text"
                true
            }
        }
        column.addView(field)
        password = EditText(this).apply {
            hint = "Password"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        column.addView(password)
        column.addView(CheckBox(this).apply { text = "Remember me" })
        (1..60).forEach { n -> column.addView(TextView(this).apply { text = "Row $n"; textSize = 18f; setPadding(0, pad, 0, pad) }) }
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(column)
        })
    }

    companion object {
        const val TITLE = "MuseDive test target"
    }
}
