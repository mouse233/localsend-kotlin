package io.github.mouse233.localsendkotlin.ui

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import io.github.mouse233.localsendkotlin.R
import io.github.mouse233.localsendkotlin.model.DeviceSendStatus
import io.github.mouse233.localsendkotlin.model.RemoteDevice
import io.github.mouse233.localsendkotlin.settings.DeviceType

class DeviceAdapter(
    private val onDeviceClick: (RemoteDevice) -> Unit,
    private val onInfoClick: (View, RemoteDevice) -> Unit,
    private val isFavorite: (String) -> Boolean
) : RecyclerView.Adapter<DeviceAdapter.DeviceViewHolder>() {

    private val devices = mutableListOf<RemoteDevice>()
    private var deviceStatuses: Map<String, DeviceSendStatus> = emptyMap()

    fun submitDevices(newDevices: List<RemoteDevice>) {
        val oldDevices = devices.toList()
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldDevices.size
            override fun getNewListSize(): Int = newDevices.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldDevices[oldItemPosition].selectionKey() == newDevices[newItemPosition].selectionKey()
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldDevices[oldItemPosition] == newDevices[newItemPosition]
        })
        devices.clear()
        devices.addAll(newDevices)
        diff.dispatchUpdatesTo(this)
    }

    fun submitDeviceStatuses(statuses: Map<String, DeviceSendStatus>) {
        val snapshot = LinkedHashMap(statuses)
        if (deviceStatuses == snapshot) return
        deviceStatuses = snapshot
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount)
    }

    fun refreshFavoriteStates() {
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DeviceViewHolder {
        val itemView = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_device, parent, false)
        ThemeColors.apply(itemView)
        return DeviceViewHolder(itemView)
    }

    override fun onBindViewHolder(holder: DeviceViewHolder, position: Int) {
        val device = devices[position]
        val status = deviceStatuses[device.selectionKey()]
        holder.bind(device, status, onDeviceClick, onInfoClick, isFavorite)
    }

    override fun getItemCount(): Int = devices.size

    class DeviceViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val alias: TextView = itemView.findViewById(R.id.device_alias)
        private val details: TextView = itemView.findViewById(R.id.device_details)
        private val progressBar: ProgressBar = itemView.findViewById(R.id.device_transfer_progress)
        private val deviceTypeIcon: ImageView = itemView.findViewById(R.id.device_type_icon)
        private val trustedIcon: ImageView = itemView.findViewById(R.id.device_trusted_icon)
        private val infoButton: ImageView = itemView.findViewById(R.id.device_info_button)

        fun bind(
            device: RemoteDevice,
            sendStatus: DeviceSendStatus?,
            onDeviceClick: (RemoteDevice) -> Unit,
            onInfoClick: (View, RemoteDevice) -> Unit,
            isFavorite: (String) -> Boolean
        ) {
            val context = itemView.context
            alias.text = device.alias
            val deviceType = DeviceType.fromValue(device.deviceType)
            deviceTypeIcon.setImageResource(deviceTypeIconResource(deviceType))
            val primaryColor = ThemeColors.primaryColor(context)
            deviceTypeIcon.imageTintList = ColorStateList.valueOf(primaryColor)
            deviceTypeIcon.contentDescription = context.getString(deviceTypeLabelResource(deviceType))
            infoButton.imageTintList = ColorStateList.valueOf(primaryColor)
            val favorite = isFavorite(device.fingerprint)
            trustedIcon.visibility = if (favorite) View.VISIBLE else View.GONE
            trustedIcon.imageTintList = ColorStateList.valueOf(primaryColor)
            trustedIcon.contentDescription = context.getString(R.string.trusted_device)

            val dark = ThemeColors.isDark(context)
            val secondaryTextColor = ContextCompat.getColor(
                context,
                if (dark) R.color.dark_secondary_text else R.color.secondary_text
            )
            if (sendStatus == null) {
                val deviceName = device.deviceModel ?: device.deviceType ?: "Unknown device"
                details.visibility = View.VISIBLE
                details.text = context.getString(
                    R.string.device_details_format,
                    deviceName,
                    device.address,
                    device.port
                )
                details.setTextColor(secondaryTextColor)
                progressBar.visibility = View.GONE
            } else if (sendStatus.state == DeviceSendStatus.State.SENDING) {
                // Keep TextView INVISIBLE rather than GONE so the row keeps its exact 1-line height.
                details.visibility = View.INVISIBLE
                progressBar.visibility = View.VISIBLE
                progressBar.progressTintList = ColorStateList.valueOf(primaryColor)
                progressBar.isIndeterminate = false
                progressBar.progress = (sendStatus.progressPercent ?: 0).coerceIn(0, 100)
            } else {
                details.visibility = View.VISIBLE
                details.text = sendStatus.message
                details.setTextColor(
                    when (sendStatus.state) {
                        DeviceSendStatus.State.FAILED -> ContextCompat.getColor(
                            context,
                            if (dark) R.color.theme_red else R.color.theme_red_pressed
                        )
                        DeviceSendStatus.State.CANCELLED -> secondaryTextColor
                        DeviceSendStatus.State.PREPARING,
                        DeviceSendStatus.State.WAITING,
                        DeviceSendStatus.State.SENDING,
                        DeviceSendStatus.State.COMPLETED -> primaryColor
                    }
                )
                progressBar.visibility = View.GONE
            }

            itemView.setOnClickListener { onDeviceClick(device) }
            infoButton.setOnClickListener { view -> onInfoClick(view, device) }
        }

        private fun deviceTypeIconResource(type: DeviceType): Int = when (type) {
            DeviceType.MOBILE -> R.drawable.ic_device
            DeviceType.DESKTOP -> R.drawable.ic_desktop
            DeviceType.WEB -> R.drawable.ic_language
            DeviceType.HEADLESS -> R.drawable.ic_code
            DeviceType.SERVER -> R.drawable.ic_server
        }

        private fun deviceTypeLabelResource(type: DeviceType): Int = when (type) {
            DeviceType.MOBILE -> R.string.device_type_mobile
            DeviceType.DESKTOP -> R.string.device_type_desktop
            DeviceType.WEB -> R.string.device_type_web
            DeviceType.HEADLESS -> R.string.device_type_headless
            DeviceType.SERVER -> R.string.device_type_server
        }
    }
}
