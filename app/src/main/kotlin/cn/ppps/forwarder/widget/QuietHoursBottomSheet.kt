package cn.ppps.forwarder.widget

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.widget.NumberPicker
import android.widget.TextView
import androidx.core.content.ContextCompat
import cn.ppps.forwarder.R
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton

/**
 * Reusable Material 3 Quiet Hours Bottom Sheet.
 * Replaces legacy XUI OptionsPickerView wheels in SettingsFragment and RulesEditFragment.
 */
object QuietHoursBottomSheet {

    @SuppressLint("InflateParams")
    fun show(
        context: Context,
        startIndex: Int,
        endIndex: Int,
        timeOptions: List<String>,
        onConfirm: (startIndex: Int, endIndex: Int) -> Unit,
    ): BottomSheetDialog {
        val dialog = BottomSheetDialog(context)
        if (timeOptions.isEmpty()) return dialog

        val view = LayoutInflater.from(context).inflate(R.layout.dialog_m3_quiet_hours_sheet, null)
        dialog.setContentView(view)

        val tvPreview = view.findViewById<TextView>(R.id.tv_quiet_hours_preview)
        val npStart = view.findViewById<NumberPicker>(R.id.np_quiet_start)
        val npEnd = view.findViewById<NumberPicker>(R.id.np_quiet_end)
        val btnDisable = view.findViewById<MaterialButton>(R.id.btn_quiet_disable)
        val btnCancel = view.findViewById<MaterialButton>(R.id.btn_quiet_cancel)
        val btnConfirm = view.findViewById<MaterialButton>(R.id.btn_quiet_confirm)

        val labels = timeOptions.toTypedArray()
        val maxIdx = (labels.size - 1).coerceAtLeast(0)
        val safeStart = startIndex.coerceIn(0, maxIdx)
        val safeEnd = endIndex.coerceIn(0, maxIdx)

        configurePicker(context, npStart, labels, safeStart)
        configurePicker(context, npEnd, labels, safeEnd)

        fun updatePreview(s: Int, e: Int) {
            tvPreview.text = if (s == e) {
                context.getString(R.string.picker_quiet_hours_off_badge)
            } else {
                "${labels[s]} – ${labels[e]}"
            }
        }

        updatePreview(safeStart, safeEnd)

        npStart.setOnValueChangedListener { _, _, newVal ->
            updatePreview(newVal, npEnd.value)
        }
        npEnd.setOnValueChangedListener { _, _, newVal ->
            updatePreview(npStart.value, newVal)
        }

        btnDisable.setOnClickListener {
            dialog.dismiss()
            onConfirm(0, 0)
        }
        btnCancel.setOnClickListener { dialog.dismiss() }
        btnConfirm.setOnClickListener {
            val s = npStart.value
            val e = npEnd.value
            dialog.dismiss()
            onConfirm(s, e)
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

    private fun configurePicker(
        context: Context,
        picker: NumberPicker,
        labels: Array<String>,
        initialValue: Int,
    ) {
        picker.descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
        picker.minValue = 0
        picker.maxValue = (labels.size - 1).coerceAtLeast(0)
        picker.displayedValues = labels
        picker.value = initialValue.coerceIn(0, picker.maxValue)
        picker.wrapSelectorWheel = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            picker.textColor = ContextCompat.getColor(context, R.color.md_on_surface)
            picker.textSize = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                14.5f,
                context.resources.displayMetrics
            )
        }
    }
}
