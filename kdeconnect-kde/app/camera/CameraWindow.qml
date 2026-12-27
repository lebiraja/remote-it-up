/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

import QtQuick
import QtQuick.Controls.Basic
import QtQuick.Layouts
import QtMultimedia
import dev.remoteitup.camera

/** The phone's camera, live. It is on while this window is open: closing turns it off. */
ApplicationWindow {
    id: window

    required property string device
    /** The camera that was asked for. The service may still be starting it. */
    property string wanted: control.active || "back"
    property bool failed: false

    width: 960
    height: 540 + bar.height
    minimumWidth: 540
    minimumHeight: 300
    visible: true
    title: "Phone camera"
    color: "#171815"

    function show(camera) {
        failed = false;
        wanted = camera;
        // The driver refuses a new picture size while the old one is being read
        feed.running = false;
        control.show(camera);
        failed = control.active !== camera;
        feed.running = !failed;
    }

    Component.onCompleted: Qt.callLater(show, wanted)
    onClosing: {
        feed.running = false;
        window.visible = false;
        control.stop();
        Qt.quit();
    }

    CameraControl {
        id: control
        device: window.device
        onActiveChanged: {
            if (active === "") {
                // Turned off in the widget, or the phone went away
                feed.running = false;
                window.failed = true;
            } else if (window.failed || active !== window.wanted) {
                window.wanted = active;
                window.failed = false;
                feed.running = true;
            }
        }
    }
    CameraFeed {
        id: feed
        sink: output.videoSink
    }

    component BarButton: Button {
        id: button
        property bool accent: false
        implicitHeight: 40
        leftPadding: 16
        rightPadding: 16
        spacing: 8
        icon.width: 18
        icon.height: 18
        icon.color: accent ? "#171815" : "#f2f3ee"
        palette.buttonText: accent ? "#171815" : "#f2f3ee"
        font.weight: Font.Medium
        opacity: enabled ? 1 : 0.5
        background: Rectangle {
            radius: 10
            color: button.accent ? (button.down ? "#b9d640" : button.hovered ? "#def675" : "#d4f25a")
                                 : (button.down || button.hovered ? "#33352e" : "#262822")
            border.width: button.visualFocus ? 2 : 0
            border.color: "#f2f3ee"
        }
    }

    Item {
        id: picture
        anchors { left: parent.left; right: parent.right; top: parent.top; bottom: bar.top }

        VideoOutput {
            id: output
            anchors.fill: parent
            visible: feed.live
        }
        ColumnLayout {
            anchors.centerIn: parent
            width: Math.min(parent.width - 48, 360)
            visible: !feed.live
            spacing: 16
            BusyIndicator {
                Layout.alignment: Qt.AlignHCenter
                visible: !window.failed && !feed.busy
                palette.dark: "#d4f25a"
            }
            Label {
                Layout.fillWidth: true
                horizontalAlignment: Text.AlignHCenter
                wrapMode: Text.WordWrap
                color: "#f2f3ee"
                text: window.device === "" ? "Your phone is out of reach"
                    : window.failed ? "The camera is off"
                    : feed.busy ? "Another app is using the webcam, so it cannot be shown here"
                    : window.wanted === "front" ? "Starting the front camera" : "Starting the back camera"
            }
            BarButton {
                Layout.alignment: Qt.AlignHCenter
                visible: window.failed && window.device !== ""
                accent: true
                text: "Turn it on"
                onClicked: window.show(window.wanted)
            }
        }
    }

    RowLayout {
        id: bar
        anchors { left: parent.left; right: parent.right; bottom: parent.bottom; leftMargin: 16; rightMargin: 16 }
        height: 64
        spacing: 12
        Rectangle {
            implicitWidth: 8
            implicitHeight: 8
            radius: 4
            color: feed.live ? "#d4f25a" : "#5d6056"
        }
        Label {
            Layout.fillWidth: true
            color: "#f2f3ee"
            elide: Text.ElideRight
            text: window.wanted === "front" ? "Front camera" : "Back camera"
        }
        BarButton {
            text: "Turn"
            icon.source: "qrc:/remoteitup/turn.svg"
            enabled: control.active !== ""
            onClicked: control.turn()
        }
        BarButton {
            text: "Mirror"
            icon.source: "qrc:/remoteitup/flip.svg"
            enabled: control.active !== ""
            onClicked: control.flip()
        }
        BarButton {
            text: "Switch camera"
            icon.source: "qrc:/remoteitup/switch-camera.svg"
            enabled: window.device !== ""
            onClicked: window.show(window.wanted === "front" ? "back" : "front")
        }
    }
}
