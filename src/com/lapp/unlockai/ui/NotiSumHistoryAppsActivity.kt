package com.lapp.unlockai.ui

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.LruCache
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lapp.unlockai.R
import java.text.Collator
import java.util.Locale
import java.util.concurrent.Executors

class NotiSumHistoryAppsActivity : AppCompatActivity() {

    private data class AppEntry(
        val packageName: String,
        val label: String,
        val isInstalled: Boolean,
        val pinnedOnOpen: Boolean
    )

    private lateinit var editSearch: EditText
    private lateinit var btnClearSearch: TextView
    private lateinit var tvStatus: TextView
    private lateinit var recyclerView: RecyclerView
    private lateinit var loadingLayout: View
    private lateinit var emptyView: TextView

    private val allApps = mutableListOf<AppEntry>()
    private val visibleApps = mutableListOf<AppEntry>()
    private val enabledPackages = linkedSetOf<String>()
    private val iconCache = LruCache<String, Drawable>(120)
    private val iconExecutor = Executors.newFixedThreadPool(2)
    private lateinit var adapter: HistoryAppAdapter
    @Volatile
    private var isLoaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_notisum_history_apps)
        setupBackToolbar()

        editSearch = findViewById(R.id.edit_history_app_search)
        btnClearSearch = findViewById(R.id.btn_clear_history_search)
        tvStatus = findViewById(R.id.tv_history_apps_status)
        recyclerView = findViewById(R.id.rv_history_apps)
        loadingLayout = findViewById(R.id.layout_history_loading)
        emptyView = findViewById(R.id.tv_history_apps_empty)

        adapter = HistoryAppAdapter()
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter

        btnClearSearch.setOnClickListener {
            editSearch.text?.clear()
        }

        editSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString().orEmpty()
                btnClearSearch.visibility = if (query.isNotEmpty()) View.VISIBLE else View.GONE
                if (isLoaded) {
                    applyFilter(query)
                }
            }
        })

        loadAppsAsync()
    }

    override fun onDestroy() {
        iconExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_history_apps, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_add_package_manual -> {
                showManualPackageDialog()
                true
            }
            R.id.action_reset_history_default -> {
                handleResetDefault()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun loadAppsAsync() {
        val initialEnabled = UnlockAiPrefs.getNotiSumHistoryPackages(this)
        enabledPackages.clear()
        enabledPackages.addAll(initialEnabled)

        Thread {
            val pm = packageManager
            val installed = try {
                pm.getInstalledApplications(PackageManager.GET_META_DATA)
            } catch (_: Throwable) {
                emptyList()
            }

            val entriesByPkg = LinkedHashMap<String, AppEntry>()
            val enabledSet = initialEnabled.toSet()

            for (ai in installed) {
                val pkg = ai.packageName ?: continue
                if (pkg == packageName) continue
                val isNonSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) == 0
                val isEnabled = pkg in enabledSet
                if (!isNonSystem && !isEnabled) continue

                val label = try {
                    pm.getApplicationLabel(ai).toString().trim().ifEmpty { pkg }
                } catch (_: Throwable) {
                    pkg
                }
                entriesByPkg[pkg] = AppEntry(
                    packageName = pkg,
                    label = label,
                    isInstalled = true,
                    pinnedOnOpen = isEnabled
                )
            }

            for (pkg in initialEnabled) {
                if (pkg !in entriesByPkg) {
                    entriesByPkg[pkg] = AppEntry(
                        packageName = pkg,
                        label = UnlockAiPrefs.resolveHistoryAppLabel(this, pkg),
                        isInstalled = false,
                        pinnedOnOpen = true
                    )
                }
            }

            val collator = Collator.getInstance(Locale.CHINA)
            val sorted = entriesByPkg.values.sortedWith { a, b ->
                if (a.pinnedOnOpen != b.pinnedOnOpen) {
                    return@sortedWith if (a.pinnedOnOpen) -1 else 1
                }
                val aPriority = priorityRank(a.packageName)
                val bPriority = priorityRank(b.packageName)
                if (aPriority != bPriority) {
                    return@sortedWith aPriority.compareTo(bPriority)
                }
                val labelCmp = collator.compare(a.label, b.label)
                if (labelCmp != 0) labelCmp else a.packageName.compareTo(b.packageName)
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                allApps.clear()
                allApps.addAll(sorted)
                isLoaded = true
                loadingLayout.visibility = View.GONE
                applyFilter(editSearch.text?.toString().orEmpty())
            }
        }.start()
    }

    private fun priorityRank(pkg: String): Int {
        return when (pkg) {
            UnlockAiPrefs.PKG_WECHAT -> 0
            UnlockAiPrefs.PKG_DOUYIN -> 1
            else -> 2
        }
    }

    private fun applyFilter(rawQuery: String) {
        val query = rawQuery.trim().lowercase(Locale.ROOT)
        visibleApps.clear()
        if (query.isEmpty()) {
            visibleApps.addAll(allApps)
        } else {
            for (item in allApps) {
                if (item.label.lowercase(Locale.ROOT).contains(query)
                    || item.packageName.lowercase(Locale.ROOT).contains(query)
                ) {
                    visibleApps.add(item)
                }
            }
        }
        adapter.notifyDataSetChanged()
        updateListVisibilityAndStatus(query)
    }

    private fun updateListVisibilityAndStatus(query: String) {
        if (!isLoaded) return
        if (visibleApps.isEmpty()) {
            recyclerView.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
            emptyView.text = if (query.isEmpty()) {
                "未检测到第三方非系统应用，可在右上角「⋮」手动添加包名"
            } else {
                "没有找到包含「${editSearch.text?.toString()?.trim().orEmpty()}」的应用"
            }
        } else {
            recyclerView.visibility = View.VISIBLE
            emptyView.visibility = View.GONE
        }
        val enabledCount = enabledPackages.size
        tvStatus.text = if (query.isEmpty()) {
            "已开启 $enabledCount 个 · 共 ${allApps.size} 个非系统应用"
        } else {
            "已开启 $enabledCount 个 · 当前匹配 ${visibleApps.size} 个"
        }
    }

    private fun togglePackage(entry: AppEntry) {
        val wasEnabled = entry.packageName in enabledPackages
        if (wasEnabled) {
            enabledPackages.remove(entry.packageName)
        } else {
            enabledPackages.add(entry.packageName)
        }
        UnlockAiPrefs.setNotiSumHistoryPackages(this, enabledPackages.toList())
        updateListVisibilityAndStatus(editSearch.text?.toString().orEmpty().trim())
    }

    private fun showManualPackageDialog() {
        val input = EditText(this).apply {
            hint = "如 com.ss.android.ugc.aweme.lite"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            maxLines = 1
        }
        val padH = (22 * resources.displayMetrics.density).toInt()
        val padV = (8 * resources.displayMetrics.density).toInt()
        val container = FrameLayout(this).apply {
            setPadding(padH, padV, padH, padV)
            addView(input)
        }

        AlertDialog.Builder(this)
            .setTitle("手动添加应用包名")
            .setMessage("若某个预装应用未出现在列表中，可直接输入它的完整包名开启历史记录叠加。")
            .setView(container)
            .setPositiveButton("添加并开启") { _, _ ->
                val pkg = input.text?.toString()?.trim().orEmpty()
                if (pkg.isEmpty() || pkg.contains(' ') || !pkg.contains('.')) {
                    Toast.makeText(this, "请输入合法的应用包名（如 com.example.app）", Toast.LENGTH_SHORT)
                        .show()
                    return@setPositiveButton
                }
                enabledPackages.add(pkg)
                UnlockAiPrefs.setNotiSumHistoryPackages(this, enabledPackages.toList())
                if (allApps.none { it.packageName == pkg }) {
                    val label = UnlockAiPrefs.resolveHistoryAppLabel(this, pkg)
                    val installed = try {
                        packageManager.getApplicationInfo(pkg, 0)
                        true
                    } catch (_: Throwable) {
                        false
                    }
                    allApps.add(
                        0,
                        AppEntry(
                            packageName = pkg,
                            label = label,
                            isInstalled = installed,
                            pinnedOnOpen = true
                        )
                    )
                }
                applyFilter(editSearch.text?.toString().orEmpty())
                Toast.makeText(this, "已开启「$pkg」并同步", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun handleResetDefault() {
        if (enabledPackages.size == 1 && UnlockAiPrefs.PKG_WECHAT in enabledPackages) {
            Toast.makeText(this, "当前已是默认（仅开启微信）", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("恢复默认设置")
            .setMessage("确定恢复为默认仅对「微信」查询未读通知历史吗？")
            .setPositiveButton("恢复默认") { _, _ ->
                enabledPackages.clear()
                enabledPackages.addAll(UnlockAiPrefs.DEFAULT_HISTORY_PACKAGES)
                UnlockAiPrefs.setNotiSumHistoryPackages(this, enabledPackages.toList())
                applyFilter(editSearch.text?.toString().orEmpty())
                Toast.makeText(this, "已恢复默认仅开启微信", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private inner class HistoryAppAdapter :
        RecyclerView.Adapter<HistoryAppAdapter.AppRowHolder>() {

        inner class AppRowHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            val iconView: ImageView = itemView.findViewById(R.id.iv_app_icon)
            val nameView: TextView = itemView.findViewById(R.id.tv_app_name)
            val pkgView: TextView = itemView.findViewById(R.id.tv_app_pkg)
            val switchView: SwitchCompat = itemView.findViewById(R.id.switch_app_history)
            val divider: View = itemView.findViewById(R.id.divider_app_row)
            var boundPkg: String = ""
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppRowHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_history_app_row, parent, false)
            return AppRowHolder(view)
        }

        override fun getItemCount(): Int = visibleApps.size

        override fun onBindViewHolder(holder: AppRowHolder, position: Int) {
            val item = visibleApps[position]
            holder.boundPkg = item.packageName
            holder.nameView.text = if (item.isInstalled) {
                item.label
            } else {
                "${item.label}（未安装）"
            }
            holder.pkgView.text = item.packageName
            holder.switchView.isChecked = item.packageName in enabledPackages
            holder.divider.visibility =
                if (position < visibleApps.size - 1) View.VISIBLE else View.GONE

            val cached = iconCache.get(item.packageName)
            if (cached != null) {
                holder.iconView.setImageDrawable(cached)
            } else {
                holder.iconView.setImageResource(R.drawable.ic_circle_module_ext)
                if (item.isInstalled && !iconExecutor.isShutdown) {
                    val targetPkg = item.packageName
                    iconExecutor.execute {
                        val loaded = try {
                            packageManager.getApplicationIcon(targetPkg)
                        } catch (_: Throwable) {
                            null
                        }
                        if (loaded != null) {
                            iconCache.put(targetPkg, loaded)
                            holder.iconView.post {
                                if (holder.boundPkg == targetPkg && !isFinishing && !isDestroyed) {
                                    holder.iconView.setImageDrawable(loaded)
                                }
                            }
                        }
                    }
                }
            }

            holder.itemView.setOnClickListener {
                togglePackage(item)
                holder.switchView.isChecked = item.packageName in enabledPackages
            }
        }
    }
}
