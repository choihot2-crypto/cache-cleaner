package com.modeline.cachecleaner

import android.graphics.drawable.Drawable
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.checkbox.MaterialCheckBox

/**
 * 캐시가 큰 순서로 정렬된 앱 목록 어댑터.
 * 행을 누르면 앱 정보 화면으로 이동하고, 체크박스로 정리 대상에서 뺄 수 있다.
 */
class CacheAdapter(
    private val onClick: (AppCache) -> Unit,
    private val onCheckChanged: (AppCache, Boolean) -> Unit
) : RecyclerView.Adapter<CacheAdapter.ViewHolder>() {

    private val items = ArrayList<AppCache>()
    private var selected: Set<String> = emptySet()
    private val iconCache = LruCache<String, Drawable>(160)

    fun submit(list: List<AppCache>, selectedPackages: Set<String>) {
        items.clear()
        items.addAll(list)
        selected = HashSet(selectedPackages)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_app_cache, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        holder.bind(item, item.packageName in selected)
    }

    inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val ivIcon: ImageView = view.findViewById(R.id.ivIcon)
        private val tvAppName: TextView = view.findViewById(R.id.tvAppName)
        private val tvPackage: TextView = view.findViewById(R.id.tvPackage)
        private val tvCacheSize: TextView = view.findViewById(R.id.tvCacheSize)
        private val cbSelect: MaterialCheckBox = view.findViewById(R.id.cbSelect)

        fun bind(item: AppCache, isSelected: Boolean) {
            val ctx = itemView.context
            tvAppName.text = item.label
            tvPackage.text = item.packageName
            tvCacheSize.text = Format.bytes(item.cacheBytes)

            cbSelect.setOnCheckedChangeListener(null)
            cbSelect.isChecked = isSelected
            cbSelect.setOnCheckedChangeListener { _, checked -> onCheckChanged(item, checked) }

            itemView.setOnClickListener { onClick(item) }
            ivIcon.setImageDrawable(loadIcon(ctx, item.packageName))
        }

        private fun loadIcon(ctx: android.content.Context, pkg: String): Drawable? {
            val cached = iconCache.get(pkg)
            if (cached != null) return cached
            val d = try {
                ctx.packageManager.getApplicationIcon(pkg)
            } catch (_: Exception) {
                null
            }
            if (d != null) iconCache.put(pkg, d)
            return d
        }
    }
}
