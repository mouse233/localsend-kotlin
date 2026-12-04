package io.github.mouse233.localsendkotlin.ui

import android.app.AlertDialog
import android.content.Context
import io.github.mouse233.localsendkotlin.R
import io.github.mouse233.localsendkotlin.model.TransferSortOrder
import io.github.mouse233.localsendkotlin.settings.AppSettings

internal val TransferSortOrder.labelRes: Int
    get() = when (this) {
        TransferSortOrder.NEWEST_FIRST -> R.string.transfer_sort_newest_first
        TransferSortOrder.OLDEST_FIRST -> R.string.transfer_sort_oldest_first
    }

internal fun showTransferSortOrderDialog(context: Context, settings: AppSettings, onChanged: () -> Unit) {
    val orders = TransferSortOrder.entries
    val labels = orders.map { context.getString(it.labelRes) }.toTypedArray()
    val selected = orders.indexOf(settings.transferSortOrder())
    val dialog = AlertDialog.Builder(context)
        .setTitle(R.string.transfer_sort_order)
        .setSingleChoiceItems(labels, selected) { dialog, which ->
            settings.setTransferSortOrder(orders[which])
            dialog.dismiss()
            onChanged()
        }
        .show()
    ThemeColors.apply(dialog)
}
