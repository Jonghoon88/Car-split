package com.car.splitlauncher

import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 설치된 실행 가능 앱을 검색·선택하는 다이얼로그.
 */
object AppPickerDialog {

    @Volatile
    private var cachedApps: List<LaunchableApp>? = null

    private var activeDialog: AlertDialog? = null

    fun show(activity: AppCompatActivity, currentPackage: String, onPick: (LaunchableApp) -> Unit) {
        val cached = cachedApps
        if (cached != null) {
            display(activity, cached, currentPackage, onPick)
            return
        }
        // 첫 조회는 백그라운드에서 앱 목록(아이콘 포함)을 불러온다
        val appContext = activity.applicationContext
        Thread {
            val loaded = AppRepository.loadLaunchableApps(appContext)
            cachedApps = loaded
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    display(activity, loaded, currentPackage, onPick)
                }
            }
        }.start()
    }

    private fun display(
        activity: AppCompatActivity,
        apps: List<LaunchableApp>,
        currentPackage: String,
        onPick: (LaunchableApp) -> Unit
    ) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_app_picker, null)
        val rvApps = view.findViewById<RecyclerView>(R.id.rvApps)
        val etSearch = view.findViewById<EditText>(R.id.etSearch)
        val tvEmpty = view.findViewById<TextView>(R.id.tvEmpty)

        val adapter = AppAdapter(apps, currentPackage) { app ->
            activeDialog?.dismiss()
            activeDialog = null
            onPick(app)
        }
        rvApps.layoutManager = LinearLayoutManager(activity)
        rvApps.adapter = adapter
        tvEmpty.visibility = if (apps.isEmpty()) View.VISIBLE else View.GONE

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString()?.trim().orEmpty()
                val count = adapter.applyFilter(query)
                tvEmpty.visibility = if (count == 0) View.VISIBLE else View.GONE
            }
        })

        val dialog = AlertDialog.Builder(activity, R.style.Theme_CarSplit_GlassDialog)
            .setView(view)
            .setNegativeButton("닫기", null)
            .create()
        activeDialog = dialog
        dialog.setOnDismissListener {
            if (activeDialog === dialog) activeDialog = null
        }
        dialog.show()
    }

    private class AppAdapter(
        private val allApps: List<LaunchableApp>,
        private val selectedPackage: String,
        private val onClick: (LaunchableApp) -> Unit
    ) : RecyclerView.Adapter<AppAdapter.ViewHolder>() {

        private var filtered: List<LaunchableApp> = allApps

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val icon: ImageView = view.findViewById(R.id.ivAppIcon)
            val name: TextView = view.findViewById(R.id.tvAppName)
            val pkg: TextView = view.findViewById(R.id.tvAppPackage)
            val current: TextView = view.findViewById(R.id.tvCurrent)
        }

        fun applyFilter(query: String): Int {
            val q = query.lowercase()
            filtered = if (q.isEmpty()) {
                allApps
            } else {
                allApps.filter {
                    it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
                }
            }
            notifyDataSetChanged()
            return filtered.size
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val app = filtered[position]
            holder.icon.setImageDrawable(app.icon)
            holder.name.text = app.label
            holder.pkg.text = app.packageName
            holder.current.visibility = if (app.packageName == selectedPackage) View.VISIBLE else View.GONE
            holder.itemView.setOnClickListener { onClick(app) }
        }

        override fun getItemCount(): Int = filtered.size
    }
}
