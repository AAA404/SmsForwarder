package cn.ppps.forwarder.widget

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.ppps.forwarder.R
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.util.Locale

data class PickerOption(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val iconRes: Int = 0,
    val iconDrawable: Drawable? = null,
    val badgeText: String? = null,
    val badgeDisabled: Boolean = false,
    val selected: Boolean = false,
)

/**
 * Reusable Material 3 Searchable Picker Bottom Sheet.
 * Replaces legacy XUI EditSpinner and MaterialSpinner dropdowns across the app.
 */
object PickerBottomSheet {

    @SuppressLint("InflateParams")
    fun show(
        context: Context,
        title: String,
        options: List<PickerOption>,
        searchHint: String? = null,
        showSearch: Boolean = options.size > 6,
        emptyText: String? = null,
        onSelect: (PickerOption) -> Unit,
    ): BottomSheetDialog {
        val dialog = BottomSheetDialog(context)
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_m3_picker_sheet, null)
        dialog.setContentView(view)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        val tvTitle = view.findViewById<TextView>(R.id.tv_picker_title)
        val tvCount = view.findViewById<TextView>(R.id.tv_picker_count)
        val btnClose = view.findViewById<MaterialButton>(R.id.btn_picker_close)
        val tilSearch = view.findViewById<TextInputLayout>(R.id.til_picker_search)
        val etSearch = view.findViewById<TextInputEditText>(R.id.et_picker_search)
        val rvOptions = view.findViewById<RecyclerView>(R.id.rv_picker_options)
        val tvEmpty = view.findViewById<TextView>(R.id.tv_picker_empty)

        tvTitle.text = title
        tvEmpty.text = emptyText ?: context.getString(R.string.picker_empty_default)
        btnClose.setOnClickListener { dialog.dismiss() }

        if (showSearch) {
            tilSearch.visibility = View.VISIBLE
            if (!searchHint.isNullOrBlank()) {
                etSearch.hint = searchHint
            }
        } else {
            tilSearch.visibility = View.GONE
        }

        // Cap RecyclerView height on long lists so sheet stays proportionate & stable with soft keyboard
        if (options.size > 7) {
            val maxListHeight = (context.resources.displayMetrics.heightPixels * 0.54f).toInt()
            rvOptions.layoutParams = rvOptions.layoutParams.apply {
                height = maxListHeight
            }
        }

        val adapter = PickerAdapter(options) { picked ->
            dialog.dismiss()
            onSelect(picked)
        }
        rvOptions.layoutManager = LinearLayoutManager(context)
        rvOptions.adapter = adapter

        fun updateCountAndEmpty(filteredSize: Int, isFiltering: Boolean) {
            tvCount.text = if (isFiltering) {
                context.getString(R.string.picker_count_filtered_format, filteredSize, options.size)
            } else {
                context.getString(R.string.picker_count_format, filteredSize)
            }
            val isEmpty = filteredSize == 0
            tvEmpty.visibility = if (isEmpty) View.VISIBLE else View.GONE
            rvOptions.visibility = if (isEmpty) View.GONE else View.VISIBLE
        }

        updateCountAndEmpty(options.size, isFiltering = false)

        // Auto-scroll to currently selected option if present
        val selectedIdx = options.indexOfFirst { it.selected }
        if (selectedIdx > 0) {
            rvOptions.post {
                (rvOptions.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(selectedIdx, 0)
            }
        }

        if (showSearch) {
            etSearch.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val query = s?.toString()?.trim().orEmpty()
                    if (query.isEmpty()) {
                        adapter.submitList(options)
                        updateCountAndEmpty(options.size, isFiltering = false)
                    } else {
                        val lower = query.lowercase(Locale.getDefault())
                        val filtered = options.filter { opt ->
                            opt.title.lowercase(Locale.getDefault()).contains(lower) ||
                                (opt.subtitle?.lowercase(Locale.getDefault())?.contains(lower) == true)
                        }
                        adapter.submitList(filtered)
                        updateCountAndEmpty(filtered.size, isFiltering = true)
                    }
                }
            })
        }

        dialog.setOnShowListener {
            val bottomSheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (bottomSheet != null) {
                bottomSheet.setBackgroundColor(Color.TRANSPARENT)
                val behavior = BottomSheetBehavior.from(bottomSheet)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }

        dialog.show()
        return dialog
    }

    private class PickerAdapter(
        initialItems: List<PickerOption>,
        private val onClick: (PickerOption) -> Unit,
    ) : RecyclerView.Adapter<PickerAdapter.ViewHolder>() {

        private var items: List<PickerOption> = initialItems

        @SuppressLint("NotifyDataSetChanged")
        fun submitList(newItems: List<PickerOption>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_m3_picker_row, parent, false)
            return ViewHolder(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(items[position], onClick)
        }

        class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val rowRoot: View = itemView.findViewById(R.id.layout_picker_row)
            private val ivIcon: ImageView = itemView.findViewById(R.id.iv_picker_icon)
            private val tvTitle: TextView = itemView.findViewById(R.id.tv_picker_item_title)
            private val tvSubtitle: TextView = itemView.findViewById(R.id.tv_picker_item_subtitle)
            private val tvBadge: TextView = itemView.findViewById(R.id.tv_picker_item_badge)
            private val ivCheck: ImageView = itemView.findViewById(R.id.iv_picker_check)

            fun bind(option: PickerOption, onClick: (PickerOption) -> Unit) {
                val ctx = itemView.context

                when {
                    option.iconDrawable != null -> {
                        ivIcon.visibility = View.VISIBLE
                        ivIcon.setImageDrawable(option.iconDrawable)
                    }

                    option.iconRes != 0 -> {
                        ivIcon.visibility = View.VISIBLE
                        ivIcon.setImageResource(option.iconRes)
                    }

                    else -> {
                        ivIcon.visibility = View.GONE
                        ivIcon.setImageDrawable(null)
                    }
                }

                tvTitle.text = option.title
                tvTitle.setTypeface(null, if (option.selected) Typeface.BOLD else Typeface.NORMAL)
                tvTitle.setTextColor(
                    ContextCompat.getColor(
                        ctx,
                        if (option.selected) R.color.md_on_primary_container else R.color.md_on_surface
                    )
                )

                if (!option.subtitle.isNullOrBlank()) {
                    tvSubtitle.visibility = View.VISIBLE
                    tvSubtitle.text = option.subtitle
                } else {
                    tvSubtitle.visibility = View.GONE
                }

                if (!option.badgeText.isNullOrBlank()) {
                    tvBadge.visibility = View.VISIBLE
                    tvBadge.text = option.badgeText
                    val bgColorRes = if (option.badgeDisabled) R.color.status_neutral_container else R.color.status_success_container
                    val textColorRes = if (option.badgeDisabled) R.color.status_neutral_on else R.color.status_success_on
                    ViewCompat.setBackgroundTintList(tvBadge, ColorStateList.valueOf(ContextCompat.getColor(ctx, bgColorRes)))
                    tvBadge.setTextColor(ContextCompat.getColor(ctx, textColorRes))
                } else {
                    tvBadge.visibility = View.GONE
                }

                ivCheck.visibility = if (option.selected) View.VISIBLE else View.GONE
                rowRoot.setBackgroundResource(
                    if (option.selected) R.drawable.bg_m3_picker_row_selected else R.drawable.bg_m3_picker_row
                )
                rowRoot.setOnClickListener { onClick(option) }
            }
        }
    }
}
