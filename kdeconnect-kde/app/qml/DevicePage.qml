/*
 * SPDX-FileCopyrightText: 2015 Aleix Pol Gonzalez <aleixpol@kde.org>
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

import QtQuick
import QtCore
import QtQuick.Controls as QQC2
import QtQuick.Layouts
import QtQuick.Dialogs
import QtQml.Models
import org.kde.kirigami as Kirigami
import org.kde.kdeconnect

Kirigami.ScrollablePage {
    id: root
    property QtObject currentDevice
    title: currentDevice.name

    BatteryInfo {
        id: batteryInfo
        device: root.currentDevice
    }

    ConnectivityInfo {
        id: connectivityInfo
        device: root.currentDevice
    }

    function openSettings()
    {
        for (let index = 0; index < pageStack.depth; ++index) {
            const page = pageStack.get(index);
            if (page.isPluginSettingsPage && page.device === currentDevice.id()) {
                pageStack.currentIndex = index;
                return page;
            }
        }

        return pageStack.push(
            Qt.resolvedUrl("PluginSettings.qml"),
            {device: currentDevice.id()}
        );
    }

    actions: [
        Kirigami.Action {
            icon.name: "network-disconnect"
            onTriggered: {
                root.currentDevice.unpair()
                pageStack.pop(0)
            }
            text: i18nd("kdeconnect-app", "Unpair")
            visible: root.currentDevice && root.currentDevice.isPaired
        },
        Kirigami.Action {
            icon.name: "hands-free"
            text: i18nd("kdeconnect-app", "Send ping")
            visible: root.currentDevice && root.currentDevice.isPaired && root.currentDevice.isReachable
            onTriggered: {
                root.currentDevice.pluginCall("ping", "sendPing");
            }
        },
        Kirigami.Action {
            icon.name: "settings-configure"
            text: i18n("Features")
            visible: root.currentDevice && root.currentDevice.isPaired && root.currentDevice.isReachable
            onTriggered: {
                root.openSettings();
            }
        }
    ]

    DBusProperty {
        id: announcedName
        object: DaemonDbusInterface
        read: "announcedName"
        defaultValue: ""
    }

    component MainButton: QQC2.Button {
        id: button
        property bool accent: false
        Layout.preferredHeight: 44
        leftPadding: 18
        rightPadding: 18
        contentItem: QQC2.Label {
            text: button.text
            color: button.accent ? "#171815" : Kirigami.Theme.textColor
            font.weight: Font.Medium
            horizontalAlignment: Text.AlignHCenter
            verticalAlignment: Text.AlignVCenter
        }
        background: Rectangle {
            radius: 10
            color: button.accent ? (button.down ? "#b9d640" : button.hovered ? "#def675" : "#d4f25a")
                                 : (button.down || button.hovered ? Kirigami.Theme.alternateBackgroundColor : "transparent")
            border.width: button.accent && !button.visualFocus ? 0 : button.visualFocus ? 2 : 1
            border.color: button.visualFocus ? Kirigami.Theme.textColor : Qt.alpha(Kirigami.Theme.textColor, 0.16)
        }
    }

    ListView {
        id: pluginsListView

        // Features load one by one and make the header grow upwards. Stay at the top meanwhile.
        onOriginYChanged: if (settling.running) Qt.callLater(() => contentY = originY)
        onContentHeightChanged: if (settling.running) Qt.callLater(() => contentY = originY)
        Timer {
            id: settling
            interval: 1500
            running: true
        }

        readonly property real columnWidth: Math.min(width - 48, 640)
        readonly property real columnX: (width - columnWidth) / 2

        header: Item {
            width: pluginsListView.width
            height: headerColumn.implicitHeight + 24
            ColumnLayout {
                id: headerColumn
                x: pluginsListView.columnX
                y: 24
                width: pluginsListView.columnWidth
                spacing: 24

                LinkScene {
                    Layout.fillWidth: true
                    laptopName: announcedName.value ?? ""
                    phoneName: root.currentDevice?.name ?? ""
                    links: root.currentDevice?.isReachable && root.currentDevice?.isPaired ? root.currentDevice.activeProviderNames : []
                    charge: batteryInfo.hasBattery ? batteryInfo.charge : -1
                    charging: batteryInfo.charging
                }
                RowLayout {
                    visible: sharePlugin.loaded
                    spacing: 12
                    MainButton {
                        text: dropArea.containsDrag ? i18nd("kdeconnect-app", "Drop to send") : i18nd("kdeconnect-app", "Send files")
                        accent: true
                        onClicked: fileDialog.open()
                    }
                    MainButton {
                        visible: browsePlugin.loaded
                        text: i18nd("kdeconnect-app", "Open its files")
                        onClicked: browsePlugin.onClick()
                    }
                    QQC2.Label {
                        Layout.fillWidth: true
                        text: i18nd("kdeconnect-app", "or drop files anywhere here")
                        color: Kirigami.Theme.disabledTextColor
                        elide: Text.ElideRight
                    }
                }
            }
        }

        section.property: "section"
        section.delegate: QQC2.Label {
            x: pluginsListView.columnX + 12
            width: pluginsListView.columnWidth
            topPadding: 24
            bottomPadding: 8
            color: Kirigami.Theme.disabledTextColor
            Accessible.role: Accessible.Heading
            text: switch (section) {
                case "action":
                    return i18nc("@title:group device page section header", "Do now");
                case "control":
                    return i18nc("@title:group device page section header", "Control the phone");
                case "info":
                    return i18nc("@title:group device page section header", "Connection");
            }
        }
        Accessible.role: Accessible.List

        model: DelegateModel{
            id: pluginModel
            model: pluginsListView.plugins
            groups: [
                DelegateModelGroup {name: "loadedPlugins"}
            ]
            filterOnGroup: "loadedPlugins"
            property int numberPluginsLoaded: pluginsListView.plugins.filter(plugin => !plugin.hidden && (plugin.loaded || plugin.section === "info")).length ?? 0
            onNumberPluginsLoadedChanged: update()

            function update() {
                for (let i = 0; i < items.count; ++i) {
                    let item = items.get(i);
                    item.inLoadedPlugins = !item.model.hidden && (item.model.loaded || (item.model.section === "info" && root.currentDevice.isPaired))
                }
            }

            delegate: QQC2.ItemDelegate {
                id: pluginDelegate
                readonly property bool hasSegments: modelData.segments.length > 0
                text: hasSegments ? "" : Kirigami.MnemonicData.richTextLabel
                Accessible.name: Kirigami.MnemonicData.plainTextLabel ?? modelData.name // fallback needed for KF < 6.12
                Accessible.role: modelData.clickable ? Accessible.Button : Accessible.StaticText
                implicitHeight: Math.max(implicitBackgroundHeight + topInset + bottomInset,
                                         (hasSegments ? segmentsFlow.implicitHeight : implicitContentHeight) + topPadding + bottomPadding)
                width: pluginsListView.width
                leftPadding: pluginsListView.columnX + 12
                rightPadding: pluginsListView.columnX + 12
                leftInset: pluginsListView.columnX
                topInset: 1
                bottomInset: 1
                rightInset: pluginsListView.columnX
                topPadding: 10
                bottomPadding: 10
                spacing: 14
                contentItem: RowLayout {
                    visible: !pluginDelegate.hasSegments
                    spacing: pluginDelegate.spacing
                    Kirigami.Icon {
                        source: modelData.iconName
                        isMask: true
                        color: Kirigami.Theme.disabledTextColor
                        Layout.preferredWidth: 20
                        Layout.preferredHeight: 20
                    }
                    QQC2.Label {
                        Layout.fillWidth: true
                        text: pluginDelegate.text
                        elide: Text.ElideRight
                    }
                }
                background: Rectangle {
                    radius: 10
                    color: modelData.clickable && (pluginDelegate.hovered || pluginDelegate.down) ? Kirigami.Theme.alternateBackgroundColor : "transparent"
                    border.width: pluginDelegate.visualFocus ? 2 : 0
                    border.color: Kirigami.Theme.textColor
                }
                enabled: true
                hoverEnabled: modelData.clickable
                focusPolicy: modelData.clickable ? Qt.StrongFocus : Qt.NoFocus
                onClicked: {
                    if (modelData.clickable) {
                        modelData.onClick()
                    }
                }

                Kirigami.MnemonicData.enabled: modelData.clickable && visible
                Kirigami.MnemonicData.controlType: Kirigami.MnemonicData.MenuItem
                Kirigami.MnemonicData.label: modelData.name

                Shortcut {
                    sequence: pluginDelegate.Kirigami.MnemonicData.sequence
                    onActivated: clicked()
                }

                Flow {
                    id: segmentsFlow
                    visible: pluginDelegate.hasSegments
                    x: pluginDelegate.leftPadding
                    y: pluginDelegate.topPadding + (pluginDelegate.availableHeight - height) / 2
                    width: pluginDelegate.availableWidth
                    spacing: Kirigami.Units.largeSpacing

                    Repeater {
                        model: modelData.segments
                        delegate: RowLayout {
                            required property var modelData
                            required property int index
                            spacing: pluginDelegate.spacing

                            QQC2.Label {
                                visible: index > 0
                                text: "·"
                                Layout.rightMargin: Kirigami.Units.largeSpacing - parent.spacing
                            }
                            Kirigami.Icon {
                                source: "qrc:/remoteitup/signal.svg"
                                isMask: true
                                color: Kirigami.Theme.disabledTextColor
                                Layout.preferredWidth: 20
                                Layout.preferredHeight: 20
                            }
                            QQC2.Label {
                                text: modelData.text
                            }
                        }
                    }
                }

                MouseArea {
                    anchors.fill: parent
                    visible: !modelData.clickable
                    enabled: visible
                    acceptedButtons: Qt.AllButtons
                    hoverEnabled: true
                    preventStealing: true
                }
            }
        }

        readonly property QtObject mirror: MirrorDbusInterfaceFactory.create(root.currentDevice.id())

        property list<QtObject> plugins: [
            PluginItem {
                name: i18nd("kdeconnect-app", "Media")
                iconNameOverride: "qrc:/remoteitup/media.svg"
                interfaceFactory: MprisDbusInterfaceFactory
                component: "mpris.qml"
                pluginName: "mprisremote"
                section: "control"
                device: root.currentDevice
            },
            PluginItem {
                name: i18nd("kdeconnect-app", "Notifications")
                iconNameOverride: "qrc:/remoteitup/notifications.svg"
                interfaceFactory: DeviceNotificationsDbusInterfaceFactory
                component: "NotificationPanel.qml"
                pluginName: "notifications"
                section: "control"
                device: root.currentDevice
            },
            PluginItem {
                name: i18nd("kdeconnect-app", "Touchpad")
                iconNameOverride: "qrc:/remoteitup/touchpad.svg"
                interfaceFactory: RemoteControlDbusInterfaceFactory
                component: "mousepad.qml"
                pluginName: "remotecontrol"
                section: "control"
                device: root.currentDevice
            },
            PluginItem {
                name: i18nd("kdeconnect-app", "Commands")
                iconNameOverride: "qrc:/remoteitup/commands.svg"
                interfaceFactory: RemoteCommandsDbusInterfaceFactory
                component: "runcommand.qml"
                pluginName: "remotecommands"
                section: "control"
                device: root.currentDevice
            },
            PluginItem {
                name: i18nd("kdeconnect-app", "Slide clicker")
                iconNameOverride: "qrc:/remoteitup/slides.svg"
                interfaceFactory: RemoteKeyboardDbusInterfaceFactory
                component: "presentationRemote.qml"
                pluginName: "remotecontrol"
                section: "control"
                device: root.currentDevice
                hidden: root.currentDevice.type === "phone" || root.currentDevice.type === "tablet"
            },
            PluginItem {
                name: i18nd("kdeconnect-app", "Volume")
                iconNameOverride: "qrc:/remoteitup/volume.svg"
                interfaceFactory: RemoteSystemVolumeDbusInterfaceFactory
                component: "volume.qml"
                pluginName: "remotesystemvolume"
                section: "control"
                device: root.currentDevice
            },
            PluginItem {
                readonly property QtObject sms: SmsDbusInterfaceFactory.create(root.currentDevice.id())
                pluginName: "sms"
                name: i18n("Messages")
                iconNameOverride: "qrc:/remoteitup/messages.svg"
                onClick: () => sms.launchApp();
                section: "control"
                device: root.currentDevice
            },
            PluginItem {
                pluginName: "notes"
                name: i18nd("kdeconnect-app", "Notes")
                iconNameOverride: "qrc:/remoteitup/notes.svg"
                onClick: () => applicationWindow().openNotes("")
                section: "control"
                device: root.currentDevice
            },
            PluginItem {
                pluginName: "mirror"
                name: pluginsListView.mirror.active.some(mode => mode !== "screen") ? i18nd("kdeconnect-app", "Webcam, on") : i18nd("kdeconnect-app", "Webcam")
                iconNameOverride: "qrc:/remoteitup/camera.svg"
                interfaceFactory: MirrorDbusInterfaceFactory
                component: "WebcamPage.qml"
                section: "control"
                device: root.currentDevice
            },
            PluginItem {
                pluginName: "mirror"
                name: pluginsListView.mirror.active.includes("screen") ? i18nd("kdeconnect-app", "Close its screen") : i18nd("kdeconnect-app", "See its screen")
                iconNameOverride: "qrc:/remoteitup/phone.svg"
                onClick: () => pluginsListView.mirror.toggle("screen")
                section: "action"
                device: root.currentDevice
            },
            PluginItem {
                pluginName: "mirror"
                name: i18nd("kdeconnect-app", "See its camera")
                iconNameOverride: "qrc:/remoteitup/camera.svg"
                onClick: () => pluginsListView.mirror.openCamera()
                section: "action"
                device: root.currentDevice
            },
            PluginItem {
                readonly property QtObject laptopScreen: LaptopScreenDbusInterfaceFactory.create(root.currentDevice.id())
                pluginName: "laptopscreen"
                name: laptopScreen.active ? i18nd("kdeconnect-app", "Stop showing this screen on the phone") : i18nd("kdeconnect-app", "Forget this phone's screen access")
                iconNameOverride: "qrc:/remoteitup/monitor.svg"
                onClick: () => laptopScreen.active ? laptopScreen.stop() : laptopScreen.forget()
                section: "action"
                hidden: !laptopScreen.active && !laptopScreen.allowed
                device: root.currentDevice
            },
            PluginItem {
                readonly property var lockIface: LockDeviceDbusInterfaceFactory.create(root.currentDevice.id())
                pluginName: "lockdevice"
                name: lockIface.isLocked ? i18nd("kdeconnect-app", "Unlock") : i18nd("kdeconnect-app", "Lock")
                iconNameOverride: "qrc:/remoteitup/lock.svg"
                onClick: () => lockIface.isLocked = !lockIface.isLocked;
                section: "action"
                device: root.currentDevice
            },
            PluginItem {
                readonly property var findmyphoneIface: FindMyPhoneDbusInterfaceFactory.create(root.currentDevice.id())
                pluginName: "findmyphone"
                name: i18nd("kdeconnect-app", "Ring it")
                iconNameOverride: "qrc:/remoteitup/ring.svg"
                section: "action"
                onClick: () => findmyphoneIface.ring()
                device: root.currentDevice
            },
            PluginItem {
                readonly property var clipboardIface: ClipboardDbusInterfaceFactory.create(root.currentDevice.id())
                pluginName: "clipboard"
                name: i18nd("kdeconnect-app", "Send clipboard")
                iconNameOverride: "qrc:/remoteitup/clipboard.svg"
                onClick: () => clipboardIface.sendClipboard()
                section: "action"
                device: root.currentDevice
            },
            PluginItem {
                id: sharePlugin
                pluginName: "share"
                name: i18nd("kdeconnect-app", "Send files")
                onClick: () => fileDialog.open()
                section: "action"
                hidden: true // the large button above the list
                device: root.currentDevice
            },
            PluginItem {
                id: browsePlugin
                hidden: true // the second button above the list
                readonly property QtObject sftp: SftpDbusInterfaceFactory.create(root.currentDevice.id())
                pluginName: "sftp"
                name: i18n("Browse this device")
                onClick: () => sftp.startBrowsing();
                section: "action"
                device: root.currentDevice
            },
            PluginItem {
                readonly property QtObject virtualMonitor: VirtualmonitorDbusInterfaceFactory.create(root.currentDevice.id())
                pluginName: "virtualmonitor"
                name: virtualMonitor.active ? i18n("Stop using as a second screen") : i18n("Use as a second screen")
                iconNameOverride: "qrc:/remoteitup/monitor.svg"
                onClick: () => {
                    if (virtualMonitor.active) {
                        virtualMonitor.stop();
                    } else {
                        virtualMonitor.requestVirtualMonitor();
                        if (virtualMonitor.lastError.length > 0) {
                            showPassiveNotification(virtualMonitor.lastError)
                        }
                    }
                }
                section: "action"
                device: root.currentDevice
            },
            PluginItem {
                pluginName: "battery"
                name: batteryInfo.displayString
                iconNameOverride: batteryInfo.iconName
                hidden: true // shown on the phone in the drawing
                section: "info"
                device: root.currentDevice
            },
            PluginItem {
                pluginName: "connectivity_report"
                name: connectivityInfo.displayString
                segments: connectivityInfo.segments
                hidden: !connectivityInfo.available
                section: "info"
                device: root.currentDevice
            },
            PluginItem {
                name: i18nd("kdeconnect-app", "Address: %1", root.currentDevice.connectionDescription)
                iconNameOverride: "qrc:/remoteitup/address.svg"
                hidden: !root.currentDevice.isReachable
                section: "info"
                device: root.currentDevice
            }
        ]

        DropArea {
            id: dropArea
            parent: pluginsListView
            anchors.fill: parent
            enabled: sharePlugin.loaded
            onEntered: drag => drag.accepted = drag.hasUrls
            onDropped: drop => {
                fileDialog.shareIface.shareUrls(drop.urls)
                drop.accept(Qt.CopyAction)
            }
        }

        Kirigami.PlaceholderMessage {
            text: i18nd("kdeconnect-app", "Not paired yet")
            anchors { horizontalCenter: parent.horizontalCenter; bottom: parent.bottom; bottomMargin: 48 }
            width: pluginsListView.columnWidth
            visible: root.currentDevice && root.currentDevice.isReachable && !root.currentDevice.isPaired && !root.currentDevice.isPairRequestedByPeer && !root.currentDevice.isPairRequested
            helpfulAction: Kirigami.Action {
                text: i18ndc("kdeconnect-app", "Request pairing with a given device", "Pair")
                icon.name:"network-connect"
                onTriggered: root.currentDevice.requestPairing()
            }
        }

        Kirigami.PlaceholderMessage {
            text: i18nd("kdeconnect-app", "Accept on the phone if it shows %1", root.currentDevice.verificationKey)
            anchors { horizontalCenter: parent.horizontalCenter; bottom: parent.bottom; bottomMargin: 48 }
            width: pluginsListView.columnWidth
            visible: root.currentDevice && root.currentDevice.isReachable && root.currentDevice.isPairRequested
            QQC2.BusyIndicator {
                Layout.alignment: Qt.AlignHCenter
            }
        }

        Kirigami.PlaceholderMessage {
            text: i18n("Pair if the phone shows %1", root.currentDevice.verificationKey)
            visible: root.currentDevice && root.currentDevice.isPairRequestedByPeer
            anchors { horizontalCenter: parent.horizontalCenter; bottom: parent.bottom; bottomMargin: 48 }
            width: pluginsListView.columnWidth
            spacing: Kirigami.Units.largeSpacing
            RowLayout {
                Layout.alignment: Qt.AlignHCenter
                MainButton {
                    text: i18nd("kdeconnect-app", "Pair")
                    accent: true
                    onClicked: root.currentDevice.acceptPairing()
                }

                MainButton {
                    text: i18nd("kdeconnect-app", "Not mine")
                    onClicked: root.currentDevice.cancelPairing()
                }
            }
        }

        Kirigami.PlaceholderMessage {
            visible: root.currentDevice && !root.currentDevice.isReachable
            text: i18nd("kdeconnect-app", "Out of reach")
            explanation: i18nd("kdeconnect-app", "Bring the phone near, on the same Wi-Fi or with Bluetooth on, and it links up by itself.")
            anchors { horizontalCenter: parent.horizontalCenter; bottom: parent.bottom; bottomMargin: 48 }
            width: pluginsListView.columnWidth
        }
    }

    FileDialog {
        id: fileDialog
        readonly property var shareIface: root.currentDevice ? ShareDbusInterfaceFactory.create(root.currentDevice.id()) : null
        title: i18nd("kdeconnect-app", "Please choose a file")
        currentFolder: StandardPaths.standardLocations(StandardPaths.HomeLocation)[0]
        fileMode: FileDialog.OpenFiles
        onAccepted: shareIface.shareUrls(fileDialog.selectedFiles)
    }
}
