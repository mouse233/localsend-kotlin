package io.github.mouse233.localsendkotlin

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.mouse233.localsendkotlin.model.ActiveTransferFile
import io.github.mouse233.localsendkotlin.model.ReceivedFile
import io.github.mouse233.localsendkotlin.model.RemoteDevice
import io.github.mouse233.localsendkotlin.model.TransferSession
import io.github.mouse233.localsendkotlin.model.TransferSortOrder
import io.github.mouse233.localsendkotlin.settings.AppSettings
import io.github.mouse233.localsendkotlin.transfer.IncomingReceiveOptions
import io.github.mouse233.localsendkotlin.transfer.IncomingTransferManager
import io.github.mouse233.localsendkotlin.transfer.TransferService
import io.github.mouse233.localsendkotlin.ui.ActiveTransferAdapter
import io.github.mouse233.localsendkotlin.ui.SystemBars
import io.github.mouse233.localsendkotlin.ui.ThemeColors
import io.github.mouse233.localsendkotlin.ui.showTransferSortOrderDialog

/** Displays current and finished transfer sessions from the background service. */
class TransferCenterActivity : LocalizedActivity(), TransferService.Listener {
    private lateinit var settings: AppSettings
    private lateinit var empty: TextView
    private lateinit var list: RecyclerView
    private lateinit var clearHistoryButton: View
    private var sortOrder = TransferSortOrder.NEWEST_FIRST
    private val adapter = ActiveTransferAdapter(
        onCancelFile = { sessionId, fileId -> transferService?.cancelIncomingFile(sessionId, fileId) },
        onCancelSession = ::confirmCancelSession
    )
    private var transferService: TransferService? = null
    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            transferService = (binder as TransferService.LocalBinder).service()
            transferService?.addListener(this@TransferCenterActivity)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            transferService = null
            refresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SystemBars.apply(this)
        setContentView(R.layout.activity_transfer_center)
        ThemeColors.apply(this)
        settings = AppSettings(this)
        empty = findViewById(R.id.transfer_center_empty)
        clearHistoryButton = findViewById<View>(R.id.transfer_center_clear_history).apply {
            setOnClickListener { confirmClearHistory() }
        }
        findViewById<View>(R.id.transfer_center_sort).setOnClickListener {
            showTransferSortOrderDialog(this, settings) {
                sortOrder = settings.transferSortOrder()
                refresh()
                if (adapter.itemCount > 0) list.scrollToPosition(0)
            }
        }
        findViewById<View>(R.id.transfer_center_back_button).setOnClickListener { finish() }
        list = findViewById<RecyclerView>(R.id.transfer_center_list).apply {
            layoutManager = LinearLayoutManager(this@TransferCenterActivity)
            adapter = this@TransferCenterActivity.adapter
            addItemDecoration(this@TransferCenterActivity.adapter.sessionCardDecoration(context))
            itemAnimator = null
        }
        refresh()
    }

    override fun onStart() {
        super.onStart()
        SystemBars.apply(this)
        ThemeColors.apply(this)
        sortOrder = settings.transferSortOrder()
        if (!bound) {
            bound = bindService(Intent(this, TransferService::class.java), connection, BIND_AUTO_CREATE)
        }
    }

    override fun onStop() {
        transferService?.removeListener(this)
        transferService = null
        if (bound) {
            unbindService(connection)
            bound = false
        }
        super.onStop()
    }

    override fun onDevicesChanged(devices: List<RemoteDevice>) = Unit
    override fun onDiscoveryError(message: String) = Unit

    override fun onIncomingTransferRequest(
        request: IncomingTransferManager.PrepareUploadRequest,
        decide: (IncomingReceiveOptions?) -> Unit
    ) {
        val message = request.messageText()
        val content = if (message != null) message else request.files.values.joinToString("\n") { "${it.fileName} (${formatBytes(it.size)})" }
        AlertDialog.Builder(this)
            .setTitle(getString(if (message == null) R.string.incoming_request_title else R.string.incoming_message_title, request.info.alias))
            .setMessage(content)
            .setNegativeButton(R.string.incoming_request_reject) { _, _ -> decide(null) }
            .setPositiveButton(if (message == null) R.string.incoming_request_accept else R.string.close) { _, _ ->
                decide(IncomingReceiveOptions.forAll(request, settings))
            }
            .setOnCancelListener { decide(null) }
            .create()
            .also { it.show(); ThemeColors.apply(it) }
    }

    override fun onIncomingSessionPrepared(sessionId: String, request: IncomingTransferManager.PrepareUploadRequest) =
        refresh(followLatest = true)

    override fun onOutgoingSessionPreparing(sessionId: String, files: List<ActiveTransferFile>) =
        refresh(followLatest = true)

    override fun onOutgoingChecksumProgress(sessionId: String, current: Int, total: Int) {
        adapter.setChecksumProgress(sessionId, current, total)
    }

    override fun onOutgoingSessionPrepared(sessionId: String, files: List<ActiveTransferFile>) = Unit

    override fun onOutgoingSessionStarted(preparationSessionId: String, sessionId: String, files: List<ActiveTransferFile>) {
        adapter.clearChecksumProgress(preparationSessionId)
        refresh(followLatest = true)
    }

    override fun onActiveTransfersRestored(files: List<ActiveTransferFile>) = refresh()

    override fun onTransferHistoryCleared() = refresh()

    override fun onFileReceiveProgress(file: ActiveTransferFile) = refresh()

    override fun onFileSendProgress(file: ActiveTransferFile) = refresh()

    override fun onFileReceiveCancelled(file: ActiveTransferFile, sessionComplete: Boolean) = refresh()

    override fun onFileReceiveFailed(file: ActiveTransferFile) = refresh()

    override fun onFileReceived(sessionId: String, fileId: String, file: ReceivedFile, sessionComplete: Boolean) = refresh()

    override fun onIncomingSessionCompleted(sessionId: String) = refresh()
    override fun onOutgoingSessionCompleted(sessionId: String) {
        adapter.clearChecksumProgress(sessionId)
        refresh()
    }

    override fun onUploadStatus(message: String) = Unit

    override fun onPinRequired(device: RemoteDevice, attempt: Int, reply: (String?) -> Unit) {
        val input = EditText(this).apply {
            hint = getString(R.string.pin_input_hint)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        var replied = false
        fun respond(value: String?) {
            if (replied) return
            replied = true
            reply(value)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.pin_required_title)
            .setMessage(getString(R.string.pin_required_message, device.alias, attempt))
            .setView(input)
            .setNegativeButton(R.string.cancel) { _, _ -> respond(null) }
            .setPositiveButton(R.string.submit, null)
            .setOnCancelListener { respond(null) }
            .create()
        dialog.show()
        ThemeColors.apply(dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val pin = input.text.toString().trim()
            if (pin.isEmpty()) input.error = getString(R.string.invalid_pin) else {
                dialog.dismiss()
                respond(pin)
            }
        }
    }

    override fun onUploadProgress(fileName: String, fileIndex: Int, fileCount: Int, sent: Long, total: Long, totalSent: Long, totalBytes: Long) {
    }

    override fun onTransferStateRestored(title: String, percent: Int) = Unit
    override fun onTransferFinished(message: String) = Unit
    override fun onUploadCompleted(names: List<String>) = Unit
    override fun onUploadError(message: String) = Unit

    private fun refresh(followLatest: Boolean = false) {
        // A progress callback posted before clearing history must not restore an old row.
        val files = transferService?.transferFilesSnapshot().orEmpty()
        val atTop = followLatest && sortOrder == TransferSortOrder.NEWEST_FIRST && !list.canScrollVertically(-1)
        clearHistoryButton.isEnabled = adapter.submitFiles(files, sortOrder)
        clearHistoryButton.alpha = if (clearHistoryButton.isEnabled) 1f else 0.38f
        empty.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (files.isEmpty()) View.GONE else View.VISIBLE
        if (atTop && files.isNotEmpty()) list.scrollToPosition(0)
    }

    private fun confirmClearHistory() {
        AlertDialog.Builder(this)
            .setTitle(R.string.transfer_clear_history_title)
            .setMessage(R.string.transfer_clear_history_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.transfer_clear_history) { _, _ -> transferService?.clearFinishedTransferSessions() }
            .show()
            .also { ThemeColors.apply(it) }
    }

    private fun confirmCancelSession(session: TransferSession) {
        AlertDialog.Builder(this)
            .setTitle(R.string.cancel_transfer_session_title)
            .setMessage(R.string.cancel_transfer_session_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.cancel_transfer) { _, _ ->
                when (session.direction) {
                    ActiveTransferFile.Direction.OUTGOING -> transferService?.cancelOutgoingSession(session.sessionId)
                    ActiveTransferFile.Direction.INCOMING -> transferService?.cancelIncomingSession(session.sessionId)
                }
            }
            .create()
            .also { it.show(); ThemeColors.apply(it) }
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
        bytes < 1024 * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
        else -> "%.1f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
    }
}
