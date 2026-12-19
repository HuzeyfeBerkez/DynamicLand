package com.hberkez.island

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

class AppFilterActivity : Activity() {

    private class Item(val pkg: String, val label: String, val icon: Drawable)

    private val items = mutableListOf<Item>()
    private val blocked = HashSet<String>()
    private val adapter = A()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        blocked.addAll(Prefs.blocked(this))

        val frame = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#08080A"))
        }

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(34), dp(18), dp(12))
        }
        col.addView(TextView(this).apply {
            text = getString(R.string.app_filter_title); textSize = 28f; setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        })
        col.addView(TextView(this).apply {
            text = getString(R.string.app_filter_desc)
            textSize = 13f; setTextColor(Color.parseColor("#A1A1AA"))
            setPadding(0, dp(4), 0, dp(14))
        })
        val list = ListView(this).apply {
            divider = null
            dividerHeight = dp(8)
            this.adapter = this@AppFilterActivity.adapter
        }
        col.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        frame.addView(col, FrameLayout.LayoutParams(-1, -1))
        setContentView(frame)

        Thread {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val loaded = pm.queryIntentActivities(intent, 0)
                .filter { it.activityInfo.packageName != packageName }
                .distinctBy { it.activityInfo.packageName }
                .map { Item(it.activityInfo.packageName, it.loadLabel(pm).toString(), it.loadIcon(pm)) }
                .sortedBy { it.label.lowercase() }
            runOnUiThread {
                items.clear(); items.addAll(loaded)
                adapter.notifyDataSetChanged()
            }
        }.start()
    }

    private inner class A : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = (convertView as? LinearLayout) ?: makeRow()
            val item = items[position]
            (row.getChildAt(0) as ImageView).setImageDrawable(item.icon)
            (row.getChildAt(1) as TextView).text = item.label
            val sw = row.getChildAt(2) as Switch
            sw.setOnCheckedChangeListener(null)
            sw.isChecked = item.pkg !in blocked
            sw.setOnCheckedChangeListener { _, on ->
                if (on) blocked.remove(item.pkg) else blocked.add(item.pkg)
                Prefs.setBlocked(this@AppFilterActivity, blocked)
            }
            return row
        }

        private fun makeRow(): LinearLayout {
            val row = LinearLayout(this@AppFilterActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(11), dp(14), dp(11))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#131316"))
                    cornerRadius = dp(18).toFloat()
                    setStroke(dp(1), Color.parseColor("#26262B"))
                }
                layoutParams = AbsListView.LayoutParams(-1, -2)
            }
            row.addView(ImageView(this@AppFilterActivity), LinearLayout.LayoutParams(dp(38), dp(38)))
            row.addView(TextView(this@AppFilterActivity).apply {
                setTextColor(Color.WHITE); textSize = 14.5f
                setPadding(dp(12), 0, dp(8), 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(Switch(this@AppFilterActivity).apply {
                thumbTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(Color.WHITE, Color.parseColor("#71717A"))
                )
                trackTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(Color.parseColor("#52525B"), Color.parseColor("#27272A"))
                )
            })
            return row
        }
    }
}
