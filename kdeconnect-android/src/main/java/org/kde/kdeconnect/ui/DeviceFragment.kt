/*
 * SPDX-FileCopyrightText: 2014 Albert Vaca Cintora <albertvaka@gmail.com>
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.ui

import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.activity.OnBackPressedCallback
import androidx.annotation.UiThread
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.core.content.getSystemService
import androidx.core.view.MenuProvider
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import org.kde.kdeconnect.BackgroundService
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.away.AwayActivity
import org.kde.kdeconnect.Device.PluginsChangedListener
import org.kde.kdeconnect.KdeConnect
import org.kde.kdeconnect.PairingHandler
import org.kde.kdeconnect.base.BaseFragment
import org.kde.kdeconnect.extensions.setupBottomPadding
import org.kde.kdeconnect.helpers.security.SslHelper
import org.kde.kdeconnect.plugins.Plugin
import org.kde.kdeconnect.plugins.approve.ApprovePlugin
import org.kde.kdeconnect.plugins.approve.Keys
import org.kde.kdeconnect.plugins.battery.BatteryPlugin
import org.kde.kdeconnect.plugins.laptopscreen.LaptopScreenPlugin
import org.kde.kdeconnect.plugins.mousepad.MousePadPlugin
import org.kde.kdeconnect.plugins.mpris.MprisPlugin
import org.kde.kdeconnect.plugins.power.PowerPlugin
import org.kde.kdeconnect.plugins.runcommand.RunCommandPlugin
import org.kde.kdeconnect.plugins.share.SharePlugin
import org.kde.kdeconnect.ui.compose.KdeTheme
import org.kde.kdeconnect.ui.compose.components.Route
import org.kde.kdeconnect.ui.compose.screen.device.DeviceAction
import org.kde.kdeconnect.ui.compose.screen.device.DeviceErrorScreen
import org.kde.kdeconnect.ui.compose.screen.device.DevicePairingScreen
import org.kde.kdeconnect.ui.compose.screen.device.DeviceViewModel
import org.kde.kdeconnect.ui.compose.screen.device.LaptopState
import org.kde.kdeconnect.ui.compose.screen.device.NowPlaying
import org.kde.kdeconnect.ui.compose.screen.device.PluginsScreen
import org.kde.kdeconnect_tp.R
import org.kde.kdeconnect_tp.databinding.ActivityDeviceBinding

/**
 * Main view. Displays the current device and its plugins
 */
class DeviceFragment : BaseFragment<ActivityDeviceBinding>() {

    companion object {
        private const val ARG_DEVICE_ID = "deviceId"
        private const val ARG_FROM_DEVICE_LIST = "fromDeviceList"
        private const val TAG = "KDE/DeviceFragment"
        fun newInstance(deviceId: String, fromDeviceList: Boolean): DeviceFragment {
            val frag = DeviceFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_DEVICE_ID, deviceId)
                    putBoolean(ARG_FROM_DEVICE_LIST, fromDeviceList)
                }
            }
            return frag
        }
    }

    val deviceId: String by lazy {
        arguments?.getString(ARG_DEVICE_ID)
            ?: throw RuntimeException("You must instantiate a new DeviceFragment using DeviceFragment.newInstance()")
    }

    private val device by lazy { KdeConnect.getInstance().getDevice(deviceId) }

    private val viewModel by viewModels<DeviceViewModel>()

    override fun onInflateBinding(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): ActivityDeviceBinding {
        val fromDeviceList = requireArguments().getBoolean(ARG_FROM_DEVICE_LIST, false)
        if (fromDeviceList) {
            val callback = object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    // Handle back button, so we go to the list of devices in case we came from there
                    (activity as? MainActivity)?.onDeviceSelected(null)
                }
            }
            requireActivity().onBackPressedDispatcher.addCallback(getViewLifecycleOwner(), callback)
        }
        return ActivityDeviceBinding.inflate(inflater, container, false)
    }

    /** Also while it is out of reach: that is what Away is for. */
    private fun canAway(device: Device) = device.isPaired && "AwayPlugin" in device.supportedPlugins

    private fun openAway() = startActivity(AwayActivity.intent(requireContext(), deviceId!!))

    private val menuProvider = object : MenuProvider {
        override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
            menu.clear()
            val device = device ?: return

            //Plugins button list
            val menuEntries: Collection<Plugin.PluginUiMenuEntry> = if (device.isReachable) {
                device.loadedPlugins.values.flatMap { it.getUiMenuEntries() }
            } else {
                emptyList()
            }
            for (p in menuEntries) {
                menu.add(p.name).setOnMenuItemClickListener {
                    p.onClick(requireActivity())
                    true
                }
            }
            if (canAway(device)) {
                menu.add(R.string.away_title).setOnMenuItemClickListener {
                    openAway()
                    true
                }
            }
            if (device.isPaired || device.isReachable) {
                val intent = PluginSettingsActivity.createIntent(requireActivity(), deviceId)
                menu.add(R.string.device_menu_plugins).setOnMenuItemClickListener {
                    startActivity(intent)
                    true
                }
            }
            if (device.isReachable) {
                val builder = MaterialAlertDialogBuilder(requireContext())
                builder.setTitle(requireContext().resources.getString(R.string.encryption_info_title))
                builder.setPositiveButton(requireContext().resources.getString(R.string.ok)) { dialog, _ ->
                    dialog.dismiss()
                }
                builder.setMessage(
                    "${
                        requireContext().resources.getString(R.string.my_device_fingerprint)
                    } \n ${
                        SslHelper.getCertificateHash(SslHelper.certificate)
                    } \n\n ${
                        requireContext().resources.getString(R.string.remote_device_fingerprint)
                    } \n ${
                        SslHelper.getCertificateHash(device.certificate)
                    } \n\n ${
                        requireContext().resources.getString(R.string.protocol_version)
                    } ${
                        device.protocolVersion
                    }"
                )
                menu.add(R.string.encryption_info_title).setOnMenuItemClickListener {
                    builder.show()
                    true
                }
            }
            if (device.isPaired) {
                menu.add(R.string.device_menu_unpair).setOnMenuItemClickListener {
                    device.apply {
                        // Remove listener so buttons don't show for an instant before changing the view
                        removePairingCallback(pairingCallback)
                        removePluginsChangedListener(pluginsChangedListener)
                        unpair()
                    }
                    (activity as? MainActivity)?.onDeviceSelected(null)
                    true
                }
            }
            if (device.pairStatus == PairingHandler.PairState.Requested) {
                menu.add(R.string.cancel_pairing).setOnMenuItemClickListener {
                    device.cancelPairing()
                    true
                }
            }
        }

        override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
            return true
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.deviceView.setupBottomPadding()
        device?.apply {
            removePairingCallback(pairingCallback)
            addPairingCallback(pairingCallback)
            removePluginsChangedListener(pluginsChangedListener)
            addPluginsChangedListener(pluginsChangedListener)
            viewLifecycleOwner.lifecycleScope.launch {
                viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    nameFlow.collect { setActionBarTitle(it) }
                }
            }
        } ?: run { // device is null
            Log.e(TAG, "Trying to display a device fragment but the device is not present")
            (activity as? MainActivity)?.onDeviceSelected(null)
        }
        activity?.addMenuProvider(menuProvider, viewLifecycleOwner)
        createContent()
        refreshUI()
    }

    private fun refreshDevicesAction() {
        BackgroundService.ForceRefreshConnections(requireContext())
        viewModel.setRefreshing(refreshing = true)
        binding.deviceView.postDelayed({
            if (isResumed && !isDetached) { // the view might be destroyed by now
                viewModel.setRefreshing(refreshing = false)
            }
        }, 1500)
    }

    override fun onPause() {
        viewModel.setRefreshing(refreshing = false)
        super.onPause()
    }

    private val pluginsChangedListener =
        PluginsChangedListener { activity?.runOnUiThread { refreshUI() } }

    override fun onDestroyView() {
        device?.apply {
            removePluginsChangedListener(pluginsChangedListener)
            removePairingCallback(pairingCallback)
        }
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        with(requireView()) {
            isFocusableInTouchMode = true
            requestFocus()
        }
    }

    private val revision = mutableIntStateOf(0)

    private fun createContent() {
        binding.deviceView.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                KdeTheme(context) {
                    revision.intValue // read here, so refreshUI() draws this again
                    val device = device ?: return@KdeTheme
                    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
                    val pairingErrorMessage by viewModel.pairingErrorMessage.collectAsStateWithLifecycle()

                    when (device.pairStatus) {
                        PairingHandler.PairState.Paired -> {
                            if (device.isReachable) {
                                val pluginsNeedPermissions =
                                    device.pluginsWithoutPermissions.values.filter { plugin ->
                                        device.isPluginEnabled(plugin.pluginKey)
                                    }
                                val pluginsNeedOptionalPermissions =
                                    device.pluginsWithoutOptionalPermissions.values.filter { plugin ->
                                        device.isPluginEnabled(plugin.pluginKey)
                                    }
                                val linkNames by device.linkNamesFlow.collectAsStateWithLifecycle()
                                val nowPlaying = nowPlaying(device)
                                PluginsScreen(
                                    laptop = laptopState(device, Route.of(linkNames), nowPlaying),
                                    actions = actions(device),
                                    pluginsNeedPermissions = pluginsNeedPermissions,
                                    pluginsNeedOptionalPermissions = pluginsNeedOptionalPermissions,
                                    onOpenMedia = {
                                        device.getPlugin<MprisPlugin>()?.getUiButtons()?.firstOrNull()?.onClick(requireActivity())
                                    },
                                    onPlayPause = {
                                        device.getPlugin<MprisPlugin>()?.let { shownPlayer(it)?.sendPlayPause() }
                                    },
                                    actionNeedPermissions = { plugin ->
                                        plugin.permissionExplanationDialog.show(
                                            childFragmentManager,
                                            null
                                        )
                                    },
                                    actionNeedOptionalPermissions = { plugin ->
                                        plugin.optionalPermissionExplanationDialog.show(
                                            childFragmentManager,
                                            null
                                        )
                                    }
                                )
                            } else {
                                DeviceErrorScreen(
                                    name = device.name,
                                    message = stringResource(id = R.string.unreachable_description),
                                    isRefreshing = isRefreshing,
                                    onRefresh = { refreshDevicesAction() },
                                    onAway = if (canAway(device)) ::openAway else null,
                                )
                            }
                        }

                        else -> if (!device.isReachable) {
                            DeviceErrorScreen(
                                name = device.name,
                                message = stringResource(id = R.string.unreachable_unpaired_description),
                                isRefreshing = isRefreshing,
                                onRefresh = { refreshDevicesAction() }
                            )
                        } else {
                            DevicePairingScreen(
                                name = device.name,
                                pairStatus = device.pairStatus,
                                verificationKey = device.verificationKey ?: "",
                                pairMessage = pairingErrorMessage,
                                onRequestPairing = {
                                    viewModel.setPairingErrorMessage(message =null)
                                    device.requestPairing()
                                    refreshUI()
                                },
                                onAcceptPairing = {
                                    device.acceptPairing()
                                    refreshUI()
                                },
                                onRejectPairing = {
                                    device.apply {
                                        // Remove listener so buttons don't show for an instant before changing the view
                                        removePluginsChangedListener(pluginsChangedListener)
                                        removePairingCallback(pairingCallback)
                                        cancelPairing()
                                    }
                                    (activity as? MainActivity)?.onDeviceSelected(null)
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    private fun shownPlayer(plugin: MprisPlugin): MprisPlugin.MprisPlayer? =
        plugin.playingPlayer ?: plugin.playerList.firstNotNullOfOrNull { name -> plugin.getPlayerStatus(name)?.takeIf { it.title.isNotEmpty() } }

    /** What the laptop is playing, kept up to date while the screen is shown. */
    @Composable
    private fun nowPlaying(device: Device): NowPlaying? {
        val plugin = device.getPlugin<MprisPlugin>()
        var playing by remember(plugin) { mutableStateOf<NowPlaying?>(null) }
        DisposableEffect(plugin) {
            val update = {
                playing = plugin?.let(::shownPlayer)?.let { NowPlaying(it.title, it.artist, it.isPlaying) }
            }
            plugin?.setPlayerStatusUpdatedHandler(TAG, update)
            plugin?.setPlayerListUpdatedHandler(TAG, update)
            onDispose {
                plugin?.removePlayerStatusUpdatedHandler(TAG)
                plugin?.removePlayerListUpdatedHandler(TAG)
            }
        }
        return playing
    }

    private fun laptopState(device: Device, route: Route, nowPlaying: NowPlaying?): LaptopState {
        // A laptop without a battery reports -1
        val battery = device.getPlugin<BatteryPlugin>()?.remoteBatteryInfo?.takeIf { it.currentCharge in 0..100 }
        val phoneCharge = requireContext().getSystemService<BatteryManager>()
            ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
        return LaptopState(device.name, route, battery?.currentCharge, battery?.isCharging == true, phoneCharge, nowPlaying)
    }

    /** Touchpad and sending files are what this is opened for most, so they come first and large. */
    private fun actions(device: Device): List<DeviceAction> = device.loadedPlugins.values.flatMap { plugin ->
        plugin.getUiButtons().map { button ->
            DeviceAction(
                name = button.name,
                icon = button.iconRes,
                main = plugin is MousePadPlugin || plugin is SharePlugin || plugin is LaptopScreenPlugin,
                reading = when (plugin) {
                    is RunCommandPlugin -> plugin.commandList.size.takeIf { it > 0 }?.toString()
                    is ApprovePlugin -> getString(if (Keys.laptop(requireContext()) != null) R.string.fingerprint_ready else R.string.fingerprint_not_set_up)
                    else -> null
                },
                onClick = { button.onClick(requireActivity()) },
            ) to when (plugin) {
                is LaptopScreenPlugin -> 0
                is MousePadPlugin -> 0
                is SharePlugin -> 1
                is MprisPlugin -> 2
                is RunCommandPlugin -> 3
                is PowerPlugin -> 4
                is ApprovePlugin -> 9
                else -> 5
            }
        }
    }.sortedWith(compareBy({ it.second }, { it.first.name })).map { it.first }

    @UiThread
    private fun refreshUI() {
        if (!hasBinding) return // in case onDestroyView has already been called
        val device = device ?: return

        //Once in-app, there is no point in keep displaying the notification if any
        device.hidePairingNotification()

        revision.intValue++
        activity?.invalidateOptionsMenu()
    }

    private val pairingCallback: PairingHandler.PairingCallback =
        object : PairingHandler.PairingCallback {
            override fun incomingPairRequest() {
                activity?.runOnUiThread { refreshUI() }
            }

            override fun pairingSuccessful() {
                val accessibilityManager = requireContext().getSystemService<AccessibilityManager>()
                if (accessibilityManager?.isEnabled == true) {
                    @Suppress("DEPRECATION")
                    val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        AccessibilityEvent(AccessibilityEvent.TYPE_ANNOUNCEMENT)
                    } else {
                        AccessibilityEvent.obtain(AccessibilityEvent.TYPE_ANNOUNCEMENT)
                    }
                    event.text.add(getString(R.string.pair_succeeded))
                    accessibilityManager.sendAccessibilityEvent(event)
                }
                activity?.runOnUiThread { refreshUI() }
            }

            override fun pairingFailed(error: String) {
                activity?.runOnUiThread {
                    viewModel.setPairingErrorMessage(message =error)
                    refreshUI()
                }
            }

            override fun unpaired(device: Device) {
                activity?.runOnUiThread {
                    viewModel.setPairingErrorMessage(message =null)
                    refreshUI()
                }
            }
        }

}
