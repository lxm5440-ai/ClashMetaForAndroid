package com.github.kr328.clash.design

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.core.model.ProxyGroup
import com.github.kr328.clash.design.dialog.AppBottomSheetDialog
import com.github.kr328.clash.design.util.resolveThemedColor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class NodeSheet(
    private val context: Context,
    private val scope: CoroutineScope,
    private val loadNames: suspend () -> List<String>,
    private val loadGroup: suspend (String) -> ProxyGroup,
    private val selectNode: suspend (String, String) -> Unit,
    private val testGroup: suspend (String, (String) -> Unit) -> Unit,
    private val badgeFor: (String) -> String = { "" },
    private val scopeOf: () -> Set<String> = { setOf("SG", "JP", "US", "TW") },
    private val claimedOf: (String) -> String? = { null },
    private val onScope: suspend (Set<String>) -> Unit = {},
    private val openFull: () -> Unit,
    private val onChanged: suspend () -> Unit,
) {
    private lateinit var dialog: AppBottomSheetDialog
    private lateinit var groupBar: LinearLayout
    private lateinit var scopeBar: LinearLayout
    private lateinit var tvTest: TextView
    private lateinit var tvEmpty: TextView
    private lateinit var list: RecyclerView

    private val adapter = NodeAdapter()
    private var names: List<String> = emptyList()
    private var current: String = ""

    fun show() {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_orion_nodes, null)

        groupBar = view.findViewById(R.id.nodeGroups)
        scopeBar = view.findViewById(R.id.nodeScope)
        tvTest = view.findViewById(R.id.nodeTest)
        tvEmpty = view.findViewById(R.id.nodeEmpty)
        list = view.findViewById(R.id.nodeList)

        list.layoutManager = LinearLayoutManager(context)
        list.adapter = adapter
        list.layoutParams.height = (context.resources.displayMetrics.heightPixels * 0.45f).toInt()

        adapter.onClick = { proxy ->
            scope.launch(Dispatchers.Main) {
                try {
                    selectNode(current, proxy.name)
                    reload()
                    onChanged()
                } catch (e: Exception) {
                }

                dialog.dismiss()
            }
        }

        tvTest.setOnClickListener { runTest() }
        view.findViewById<View>(R.id.nodeFull).setOnClickListener {
            dialog.dismiss()
            openFull()
        }

        dialog = AppBottomSheetDialog(context)
        dialog.setContentView(view)
        dialog.show()

        scope.launch(Dispatchers.Main) {
            names = try {
                loadNames()
            } catch (e: Exception) {
                emptyList()
            }

            if (names.isEmpty()) {
                tvEmpty.visibility = View.VISIBLE
                list.visibility = View.GONE
            } else {
                buildChips()
                buildScope()
                select(names.first())
            }
        }
    }

    private fun buildChips() {
        groupBar.removeAllViews()

        names.forEach { name ->
            val chip = TextView(context).apply {
                text = name
                textSize = 13f
                setPadding(dp(14), dp(7), dp(14), dp(7))
                tag = name
                setOnClickListener { select(name) }
            }

            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = dp(8)

            groupBar.addView(chip, lp)
        }
    }

    private fun styleChips() {
        val primary = context.resolveThemedColor(com.google.android.material.R.attr.colorPrimary)

        for (i in 0 until groupBar.childCount) {
            val chip = groupBar.getChildAt(i) as TextView
            val on = chip.tag == current

            chip.setBackgroundResource(if (on) R.drawable.bg_orion_chip_on else R.drawable.bg_orion_chip_off)
            chip.setTextColor(if (on) ContextCompat.getColor(context, android.R.color.white) else primary)
        }
    }

    // 新加坡/日本/美国/台湾四个板块各自一个开关按钮，任意组合（只台/新日/日美台…），至少留一个。
    // 自动组只从开着的地区里选识别为真的节点，列表也只显示开着的地区。
    private fun buildScope() {
        scopeBar.removeAllViews()
        val regions = listOf("SG" to "新加坡", "JP" to "日本", "US" to "美国", "TW" to "台湾")
        val curScope = scopeOf()
        regions.forEach { (code, label) ->
            val on = code in curScope
            val chip = TextView(context).apply {
                text = (if (on) "✓ " else "") + label
                textSize = 13f
                setPadding(dp(14), dp(7), dp(14), dp(7))
                setBackgroundResource(if (on) R.drawable.bg_orion_chip_on else R.drawable.bg_orion_chip_off)
                setTextColor(
                    if (on) ContextCompat.getColor(context, android.R.color.white)
                    else context.resolveThemedColor(com.google.android.material.R.attr.colorPrimary)
                )
                setOnClickListener {
                    val cur = scopeOf().toMutableSet()
                    if (code in cur) {
                        if (cur.size <= 1) return@setOnClickListener
                        cur.remove(code)
                    } else cur.add(code)
                    scope.launch(Dispatchers.Main) {
                        try { onScope(cur) } catch (e: Exception) {}
                        buildScope()
                        try { reload() } catch (e: Exception) {}
                        onChanged()
                    }
                }
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = dp(8)
            scopeBar.addView(chip, lp)
        }
    }

    private fun select(name: String) {
        current = name
        styleChips()

        scope.launch(Dispatchers.Main) {
            try {
                reload()
            } catch (e: Exception) {
            }
        }
    }

    private suspend fun reload() {
        val name = current
        val group = loadGroup(name)

        if (name == current) {
            val scope = scopeOf()
            val shown = group.proxies.filter { p ->
                val c = claimedOf(p.name)
                p.isGroup || c == null || c !in setOf("SG", "JP", "US", "TW") || c in scope
            }
            adapter.submit(shown, group.now, group.type == "Selector", badgeFor)
            // 选了台湾但订阅里没有台湾节点：明说，不让用户以为台湾组坏了/卡死
            val hasTw = group.proxies.any { !it.isGroup && claimedOf(it.name) == "TW" }
            if ("TW" in scope && !hasTw && group.proxies.any { !it.isGroup }) {
                tvEmpty.text = "订阅里没有台湾节点，自动优选只从其他已选地区选"
                tvEmpty.visibility = View.VISIBLE
            } else if (group.proxies.isNotEmpty()) {
                tvEmpty.visibility = View.GONE
            }
        }
    }

    private fun runTest() {
        if (current.isEmpty() || !tvTest.isEnabled) return

        tvTest.isEnabled = false
        tvTest.setText(R.string.orion_testing)

        scope.launch(Dispatchers.Main) {
            try {
                testGroup(current) { msg ->
                    scope.launch(Dispatchers.Main) { tvTest.text = msg }
                }
                reload()
                onChanged()
            } catch (e: Exception) {
            } finally {
                tvTest.setText(R.string.orion_test)
                tvTest.isEnabled = true
            }
        }
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    private class NodeAdapter : RecyclerView.Adapter<NodeAdapter.Holder>() {
        private var items: List<Proxy> = emptyList()
        private var now: String = ""
        private var selectable: Boolean = false
        private var badgeFor: (String) -> String = { "" }

        var onClick: (Proxy) -> Unit = {}

        class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val row: View = view
            val name: TextView = view.findViewById(R.id.nodeName)
            val badge: TextView = view.findViewById(R.id.nodeBadge)
            val delay: TextView = view.findViewById(R.id.nodeDelay)
            val check: TextView = view.findViewById(R.id.nodeCheck)
        }

        fun submit(proxies: List<Proxy>, now: String, selectable: Boolean, badgeFor: (String) -> String = { "" }) {
            this.items = proxies.toList()
            this.now = now
            this.selectable = selectable
            this.badgeFor = badgeFor
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            return Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_orion_node, parent, false))
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val proxy = items[position]
            val c = holder.row.context
            val selected = proxy.name == now

            holder.name.text = proxy.title
            val badge = badgeFor(proxy.name)
            holder.badge.text = badge
            holder.badge.visibility = if (badge.isEmpty()) View.GONE else View.VISIBLE
            holder.badge.setTextColor(
                ContextCompat.getColor(
                    c,
                    when {
                        badge.startsWith("真") -> R.color.orion_ok_text
                        badge.startsWith("假") -> R.color.orion_warn_text
                        else -> R.color.orion_orange
                    }
                )
            )
            holder.check.visibility = if (selected) View.VISIBLE else View.INVISIBLE

            if (selected) {
                holder.row.setBackgroundResource(R.drawable.bg_orion_node_selected)
            } else {
                holder.row.background = null
            }

            val d = proxy.delay
            if (d in 1..Short.MAX_VALUE.toInt()) {
                holder.delay.text = "${d}ms"
                holder.delay.setTextColor(
                    ContextCompat.getColor(
                        c,
                        when {
                            d < 300 -> R.color.orion_ok_text
                            d < 800 -> R.color.orion_orange
                            else -> R.color.orion_warn_text
                        }
                    )
                )
            } else {
                holder.delay.text = ""
            }

            if (selectable) {
                holder.row.setOnClickListener { onClick(proxy) }
            } else {
                holder.row.setOnClickListener(null)
                holder.row.isClickable = false
            }
        }
    }
}
