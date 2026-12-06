package io.github.mouse233.localsendkotlin.ui

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.os.ConfigurationCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.mouse233.localsendkotlin.R
import io.github.mouse233.localsendkotlin.model.ActiveTransferFile
import io.github.mouse233.localsendkotlin.model.TransferSession
import io.github.mouse233.localsendkotlin.model.TransferSortOrder
import io.github.mouse233.localsendkotlin.model.groupTransferSessions
import io.github.mouse233.localsendkotlin.model.isCancelled
import io.github.mouse233.localsendkotlin.model.isFinishedTransferSession
import java.util.Date
import java.util.Locale

class ActiveTransferAdapter(
    private val onCancelFile: (String, String) -> Unit,
    private val onCancelSession: (String) -> Unit
) : RecyclerView.Adapter<ActiveTransferAdapter.ViewHolder>() {
    private val rows = mutableListOf<Row>()
    private val checksumProgress = LinkedHashMap<String, ChecksumProgress>()

    fun sessionCardDecoration(context: Context): RecyclerView.ItemDecoration {
        val dark = ThemeColors.isDark(context)
        val borderColor = if (dark) R.color.dark_item_border else R.color.item_border
        val density = context.resources.displayMetrics.density
        val radius = (10 * density).toInt()
        val background = GradientDrawable().apply {
            cornerRadius = radius.toFloat()
            setColor(ContextCompat.getColor(context, if (dark) R.color.dark_surface else android.R.color.white))
            setStroke(density.toInt().coerceAtLeast(1), ContextCompat.getColor(context, borderColor))
        }

        // Draw a single card behind each visible session while recycling individual file rows.
        return object : RecyclerView.ItemDecoration() {
            override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
                val layout = parent.layoutManager as LinearLayoutManager
                val firstVisible = layout.findFirstVisibleItemPosition()
                if (firstVisible == RecyclerView.NO_POSITION) return
                val lastVisible = layout.findLastVisibleItemPosition().coerceAtMost(rows.lastIndex)

                var start = firstVisible
                while (start <= lastVisible) {
                    if (rows[start] is Row.DateLabel) {
                        start++
                        continue
                    }
                    var end = start
                    while (end < lastVisible && rows[end + 1] is Row.File) end++

                    val top = layout.findViewByPosition(start)
                    val bottom = layout.findViewByPosition(end)
                    if (top != null && bottom != null) {
                        // Offscreen rows continue past the viewport without a rounded edge.
                        val topEdge = if (rows[start] is Row.Header) top.top else top.top - radius
                        val bottomEdge = if (rows.getOrNull(end + 1) is Row.File) bottom.bottom + radius else bottom.bottom
                        background.setBounds(top.left, topEdge, bottom.right, bottomEdge)
                        background.draw(canvas)
                    }
                    start = end + 1
                }
            }
        }
    }

    fun setChecksumProgress(sessionId: String, current: Int, total: Int) {
        checksumProgress[sessionId] = ChecksumProgress(current, total)
        val position = rows.indexOfFirst { it is Row.Header && it.session.sessionId == sessionId }
        if (position >= 0) notifyItemChanged(position)
    }

    fun clearChecksumProgress(sessionId: String) {
        if (checksumProgress.remove(sessionId) != null) {
            val position = rows.indexOfFirst { it is Row.Header && it.session.sessionId == sessionId }
            if (position >= 0) notifyItemChanged(position)
        }
    }

    /** Returns whether the list contains a completed session. */
    fun submitFiles(newFiles: List<ActiveTransferFile>, sortOrder: TransferSortOrder): Boolean {
        val sessions = groupTransferSessions(newFiles, sortOrder)
        val canClearHistory = sessions.any { it.files.isFinishedTransferSession() }
        val newRows = sessions.flatMap { session ->
            listOf(
                Row.DateLabel(session.sessionId, session.direction, session.startedAtMillis),
                Row.Header(session)
            ) + session.files.map { Row.File(it) }
        }
        if (rows == newRows) return canClearHistory
        val oldRows = rows.toList()
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = oldRows.size
            override fun getNewListSize() = newRows.size
            override fun areItemsTheSame(oldPosition: Int, newPosition: Int) = oldRows[oldPosition].key == newRows[newPosition].key
            override fun areContentsTheSame(oldPosition: Int, newPosition: Int) = oldRows[oldPosition] == newRows[newPosition]
        })
        rows.clear()
        rows.addAll(newRows)
        diff.dispatchUpdatesTo(this)
        return canClearHistory
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val layout = when (viewType) {
            VIEW_TYPE_DATE -> R.layout.item_transfer_session_date
            VIEW_TYPE_HEADER -> R.layout.item_transfer_session
            else -> R.layout.item_active_transfer
        }
        val itemView = LayoutInflater.from(parent.context).inflate(layout, parent, false)
        ThemeColors.apply(itemView)
        return when (viewType) {
            VIEW_TYPE_DATE -> DateViewHolder(itemView as TextView)
            VIEW_TYPE_HEADER -> HeaderViewHolder(itemView)
            else -> FileViewHolder(itemView)
        }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.DateLabel -> (holder as DateViewHolder).bind(row.startedAtMillis)
            is Row.Header -> (holder as HeaderViewHolder).bind(row.session, checksumProgress[row.session.sessionId], onCancelSession)
            is Row.File -> (holder as FileViewHolder).bind(row.file, onCancelFile)
        }
    }

    override fun getItemViewType(position: Int) = when (rows[position]) {
        is Row.DateLabel -> VIEW_TYPE_DATE
        is Row.Header -> VIEW_TYPE_HEADER
        is Row.File -> VIEW_TYPE_FILE
    }
    override fun getItemCount() = rows.size

    private sealed class Row {
        abstract val key: String

        data class DateLabel(
            val sessionId: String,
            val direction: ActiveTransferFile.Direction,
            val startedAtMillis: Long
        ) : Row() {
            override val key = "date:$direction:$sessionId"
        }

        data class Header(val session: TransferSession) : Row() {
            override val key = "header:${session.direction}:${session.sessionId}"
        }

        data class File(val file: ActiveTransferFile) : Row() {
            override val key = "file:${file.direction}:${file.sessionId}:${file.fileId}"
        }
    }

    open class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView)

    private class DateViewHolder(private val label: TextView) : ViewHolder(label) {
        fun bind(startedAtMillis: Long) {
            // The surrounding Activity may use a different, app-selected locale.
            val systemLocale = ConfigurationCompat.getLocales(Resources.getSystem().configuration)[0] ?: Locale.getDefault()
            val context = label.context.createConfigurationContext(Configuration().apply { setLocale(systemLocale) })
            val startedAt = Date(startedAtMillis)
            val date = DateFormat.getDateFormat(context).format(startedAt)
            val time = DateFormat.getTimeFormat(context).format(startedAt)
            label.text = "$date $time"
        }
    }

    class HeaderViewHolder(itemView: View) : ViewHolder(itemView) {
        private val title: TextView = itemView.findViewById(R.id.transfer_session_title)
        private val summary: TextView = itemView.findViewById(R.id.transfer_session_summary)
        private val preparationProgress: ProgressBar = itemView.findViewById(R.id.transfer_session_progress)
        private val cancel: Button = itemView.findViewById(R.id.transfer_session_cancel)

        fun bind(session: TransferSession, checksumProgress: ChecksumProgress?, onCancelSession: (String) -> Unit) {
            val isPreparing = session.direction == ActiveTransferFile.Direction.OUTGOING && checksumProgress != null
            if (isPreparing) {
                title.text = itemView.context.getString(R.string.transfer_checksum_progress, checksumProgress!!.current, checksumProgress.total)
            } else {
                title.setText(if (session.direction == ActiveTransferFile.Direction.OUTGOING) R.string.transfer_session_sending else R.string.transfer_session_receiving)
            }
            val total = session.files.sumOf { it.totalBytes }
            val transferred = session.files.sumOf { it.receivedBytes.coerceAtLeast(0L) }
            summary.text = if (session.isCancelled()) {
                itemView.context.getString(R.string.transfer_cancelled)
            } else if (session.files.all { it.totalBytes >= 0L }) {
                itemView.context.getString(R.string.transfer_session_summary, session.files.size, formatBytes(transferred), formatBytes(total))
            } else {
                itemView.context.getString(R.string.transfer_session_summary_unknown, session.files.size)
            }
            summary.visibility = if (isPreparing) View.GONE else View.VISIBLE
            preparationProgress.visibility = if (isPreparing) View.VISIBLE else View.GONE
            if (isPreparing) {
                preparationProgress.progress = (((checksumProgress!!.current - 1) * 100L) / checksumProgress.total.coerceAtLeast(1)).toInt().coerceIn(0, 100)
            }
            val canCancel = session.files.any {
                it.status == ActiveTransferFile.Status.WAITING || it.status == ActiveTransferFile.Status.TRANSFERRING
            }
            cancel.visibility = if (canCancel) View.VISIBLE else View.GONE
            cancel.setText(R.string.cancel_transfer)
            cancel.setOnClickListener { onCancelSession(session.sessionId) }
        }
    }

    data class ChecksumProgress(val current: Int, val total: Int)

    class FileViewHolder(itemView: View) : ViewHolder(itemView) {
        private val name: TextView = itemView.findViewById(R.id.active_transfer_name)
        private val status: TextView = itemView.findViewById(R.id.active_transfer_status)
        private val progressLabel: TextView = itemView.findViewById(R.id.active_transfer_progress_label)
        private val progress: ProgressBar = itemView.findViewById(R.id.active_transfer_progress)
        private val cancel: Button = itemView.findViewById(R.id.active_transfer_cancel)

        fun bind(file: ActiveTransferFile, onCancelFile: (String, String) -> Unit) {
            name.text = file.fileName
            status.text = when (file.status) {
                ActiveTransferFile.Status.COMPLETED -> itemView.context.getString(if (file.direction == ActiveTransferFile.Direction.OUTGOING) R.string.transfer_sent else R.string.transfer_completed)
                ActiveTransferFile.Status.CANCELLED -> ""
                ActiveTransferFile.Status.FAILED -> ""
                ActiveTransferFile.Status.WAITING, ActiveTransferFile.Status.TRANSFERRING -> ""
            }
            status.visibility = if (file.status == ActiveTransferFile.Status.WAITING || file.status == ActiveTransferFile.Status.TRANSFERRING || file.status == ActiveTransferFile.Status.FAILED || file.status == ActiveTransferFile.Status.CANCELLED) View.GONE else View.VISIBLE
            progress.progress = if (file.totalBytes > 0) ((file.receivedBytes * 100L) / file.totalBytes).toInt().coerceIn(0, 100) else 0
            progressLabel.text = if (file.status == ActiveTransferFile.Status.FAILED) {
                itemView.context.getString(R.string.transfer_failed)
            } else if (file.status == ActiveTransferFile.Status.CANCELLED) {
                itemView.context.getString(R.string.transfer_cancelled)
            } else if (file.totalBytes >= 0) {
                itemView.context.getString(R.string.transfer_progress_bytes, formatBytes(file.receivedBytes.coerceAtLeast(0L)), formatBytes(file.totalBytes))
            } else {
                itemView.context.getString(R.string.transfer_progress_bytes_unknown, formatBytes(file.receivedBytes.coerceAtLeast(0L)))
            }
            val canCancelThisFile = file.direction == ActiveTransferFile.Direction.INCOMING &&
                (file.status == ActiveTransferFile.Status.WAITING || file.status == ActiveTransferFile.Status.TRANSFERRING)
            cancel.visibility = if (canCancelThisFile) View.VISIBLE else View.GONE
            cancel.setText(R.string.cancel_file)
            cancel.setOnClickListener { onCancelFile(file.sessionId, file.fileId) }
        }
    }

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_FILE = 1
        private const val VIEW_TYPE_DATE = 2

        private fun formatBytes(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
            bytes < 1024 * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
            else -> "%.1f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
        }
    }
}
