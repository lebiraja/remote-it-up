/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Layouts
import QtMultimedia
import org.kde.kirigami as Kirigami
import org.kde.kdeconnect.app

/** The phone's camera as this laptop's webcam: on and off, which one, turned or mirrored. */
Kirigami.ScrollablePage {
    id: root

    property QtObject pluginInterface
    property QtObject device
    readonly property var active: pluginInterface?.active ?? []
    /** The camera that is on, or empty */
    readonly property string on: active.includes("back") ? "back" : active.includes("front") ? "front" : ""
    /** The camera that is on, was on last or will be turned on */
    property string camera: "back"
    readonly property bool flipped: (pluginInterface?.flipped ?? []).includes(camera)
    /** One program can read the webcam at a time, so let go of it as soon as the call's window is used */
    readonly property bool watching: on !== "" && visible && Qt.application.state === Qt.ApplicationActive

    title: "Webcam"

    onOnChanged: if (on !== "") camera = on
    onWatchingChanged: feed.running = watching
    Component.onCompleted: {
        if (on !== "") {
            camera = on;
        }
        feed.running = watching;
    }
    Component.onDestruction: feed.running = false

    CameraFeed {
        id: feed
        sink: output.videoSink
    }

    component PageButton: QQC2.AbstractButton {
        id: button
        property bool accent: false
        readonly property color ink: accent || checked ? "#171815" : Kirigami.Theme.textColor
        Layout.preferredHeight: 44
        leftPadding: 18
        rightPadding: 18
        focusPolicy: Qt.StrongFocus
        contentItem: RowLayout {
            spacing: 8
            Kirigami.Icon {
                visible: button.icon.source.toString() !== ""
                source: button.icon.source
                isMask: true
                color: button.ink
                Layout.preferredWidth: 18
                Layout.preferredHeight: 18
            }
            QQC2.Label {
                Layout.fillWidth: true
                text: button.text
                color: button.ink
                font.weight: Font.Medium
                horizontalAlignment: Text.AlignHCenter
            }
        }
        background: Rectangle {
            radius: 10
            color: button.accent || button.checked ? (button.down ? "#b9d640" : button.hovered ? "#def675" : "#d4f25a")
                                                   : (button.down || button.hovered ? Kirigami.Theme.alternateBackgroundColor : "transparent")
            border.width: button.visualFocus ? 2 : button.accent || button.checked ? 0 : 1
            border.color: button.visualFocus ? Kirigami.Theme.textColor : Qt.alpha(Kirigami.Theme.textColor, 0.16)
        }
    }
    component Caption: QQC2.Label {
        Layout.preferredWidth: 72
        color: Kirigami.Theme.disabledTextColor
    }

    Item {
        implicitHeight: column.implicitHeight + 48

        ColumnLayout {
            id: column
            y: 24
            width: Math.min(parent.width - 48, 640)
            anchors.horizontalCenter: parent.horizontalCenter
            spacing: 16

            Rectangle {
                Layout.fillWidth: true
                Layout.preferredHeight: (width - 16) * 9 / 16 + 16
                radius: 14
                color: "#171815"

                VideoOutput {
                    id: output
                    anchors.fill: parent
                    anchors.margins: 8
                    visible: feed.live
                }
                ColumnLayout {
                    anchors.centerIn: parent
                    width: Math.min(parent.width - 48, 360)
                    visible: !feed.live
                    spacing: 16
                    Kirigami.Icon {
                        Layout.alignment: Qt.AlignHCenter
                        Layout.preferredWidth: 32
                        Layout.preferredHeight: 32
                        source: "qrc:/remoteitup/camera.svg"
                        isMask: true
                        color: root.on === "" ? "#8b8f82" : "#d4f25a"
                    }
                    QQC2.Label {
                        Layout.fillWidth: true
                        horizontalAlignment: Text.AlignHCenter
                        wrapMode: Text.WordWrap
                        color: "#f2f3ee"
                        text: root.on === "" ? "The webcam is off"
                            : feed.busy ? "On, and in use by another app"
                            : !root.watching ? "On, ready for your call"
                            : root.on === "front" ? "Starting the front camera" : "Starting the back camera"
                    }
                }
            }

            PageButton {
                Layout.fillWidth: true
                accent: root.on === ""
                text: root.on === "" ? "Turn on" : "Turn off"
                onClicked: root.pluginInterface.toggle(root.on || root.camera)
            }
            RowLayout {
                spacing: 8
                Caption {
                    text: "Camera"
                }
                Repeater {
                    model: [{key: "back", name: "Back"}, {key: "front", name: "Front"}]
                    PageButton {
                        required property var modelData
                        text: modelData.name
                        checked: root.camera === modelData.key
                        onClicked: {
                            if (root.camera === modelData.key) {
                                return;
                            }
                            if (root.on !== "") {
                                root.pluginInterface.toggle(modelData.key);
                            } else {
                                root.camera = modelData.key;
                            }
                        }
                    }
                }
            }
            RowLayout {
                spacing: 8
                Caption {
                    text: "Picture"
                }
                PageButton {
                    text: "Turn"
                    icon.source: "qrc:/remoteitup/turn.svg"
                    enabled: root.on !== ""
                    onClicked: root.pluginInterface.turnCamera()
                }
                PageButton {
                    text: "Mirror"
                    icon.source: "qrc:/remoteitup/flip.svg"
                    enabled: root.on !== ""
                    checked: root.flipped
                    onClicked: root.pluginInterface.flipCamera()
                }
            }
            QQC2.Label {
                Layout.fillWidth: true
                wrapMode: Text.WordWrap
                color: Kirigami.Theme.disabledTextColor
                text: "In your call, choose the camera called mirrored-cam. Everyone there sees the picture as it is here, so writing is reversed while it is mirrored."
            }
        }
    }
}
