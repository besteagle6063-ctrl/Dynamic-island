package com.droidisland.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var b1: Button
    private lateinit var b2: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20), px(48), px(20), px(32))
        }
        fun label(t: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
            text = t
            textSize = size
            setTextColor(color)
        }
        fun add(v: View, top: Int = 12) = col.addView(
            v,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(top) }
        )

        add(label("Droid Island", 28f), 0)
        add(label("Notifications and music, in a pill.", 14f, Color.GRAY), 4)

        b1 = Button(this).apply {
            setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        }
        b2 = Button(this).apply {
            setOnClickListener {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            }
        }
        val b3 = Button(this).apply {
            text = "3 · Battery: set to unrestricted"
            setOnClickListener { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
        add(b1, 28)
        add(b2)
        add(b3)
        add(
            label(
                "Android 13+: if step 1 is greyed out, open App info for this app, tap the 3 dots, then 'Allow restricted settings'.",
                12f, Color.GRAY
            ), 8
        )

        val prefs = getSharedPreferences(IslandOverlay.PREFS, MODE_PRIVATE)
        val saved = prefs.getInt(IslandOverlay.KEY_OFFSET, 6)
        val offLabel = label("Distance from top: $saved dp", 14f, Color.LTGRAY)
        val seek = SeekBar(this).apply {
            max = 60
            progress = saved
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    offLabel.text = "Distance from top: $p dp"
                    prefs.edit().putInt(IslandOverlay.KEY_OFFSET, p).apply()
                }

                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        add(offLabel, 28)
        add(seek, 4)

        add(Button(this).apply {
            text = "Test the island"
            setOnClickListener { testIsland() }
        }, 20)
        add(
            label(
                "Tip: add the 'Music island' tile to Quick Settings to bring up music controls any time.",
                12f, Color.GRAY
            ), 12
        )

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Color.parseColor("#0B0B0C"))
        scroll.addView(col)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        val listenerOn = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?.contains(packageName) == true
        b1.text = (if (listenerOn) "✓  " else "") + "1 · Notification access"
        b2.text = (if (Settings.canDrawOverlays(this)) "✓  " else "") + "2 · Display over other apps"
    }

    private fun testIsland() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow 'Display over other apps' first", Toast.LENGTH_SHORT).show()
            return
        }
        IslandOverlay.get(this).showNotification(
            IslandNotif(
                key = "test",
                app = "Droid Island",
                title = "Alex",
                text = "Hey! Are we still on for tonight? I booked the table already, just tell me if 8 works for you and I'll confirm it with the restaurant.",
                icon = packageManager.getApplicationIcon(packageName)
            )
        )
    }
}
