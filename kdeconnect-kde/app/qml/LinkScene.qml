/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

import QtQuick
import org.kde.kirigami as Kirigami

// This laptop and the phone on one desk, with the line that joins them.
Item {
    id: root

    property alias links: line.links
    property string laptopName
    property string phoneName
    property int charge: -1 // of the phone, -1 when unknown
    property bool charging: false

    // The devices are objects, so they keep their own colors in both themes
    readonly property color glass: "#121310"
    readonly property color glassText: "#f1f2ec"
    readonly property color metal: "#3a3d36"
    readonly property real desk: height - 8

    implicitHeight: 212
    Accessible.role: Accessible.Graphic
    Accessible.name: phoneName + ", " + line.label + (charge >= 0 ? ", " + i18n("battery %1%", charge) : "")

    component Reading: Text {
        color: root.glassText
        font.family: "IBM Plex Mono"
        font.pixelSize: 13
        renderType: Text.NativeRendering
    }

    Rectangle { // desk
        y: root.desk
        width: parent.width
        height: 1
        color: Kirigami.Theme.textColor
        opacity: 0.14
    }

    Rectangle {
        id: screen
        x: 16
        width: Math.min(232, root.width * 0.42)
        height: width / 1.6
        y: root.desk - 9 - height
        topLeftRadius: 10
        topRightRadius: 10
        color: root.glass
        border { width: 2; color: root.metal }

        Reading {
            anchors { left: parent.left; top: parent.top; right: parent.right; margins: 14 }
            text: root.laptopName
            elide: Text.ElideRight
        }
    }
    Rectangle { // laptop base
        x: 2
        y: root.desk - 9
        width: screen.width + 28
        height: 9
        bottomLeftRadius: 6
        bottomRightRadius: 6
        color: root.metal
        Rectangle {
            anchors.horizontalCenter: parent.horizontalCenter
            width: 32
            height: 3
            bottomLeftRadius: 2
            bottomRightRadius: 2
            color: root.glass
        }
    }

    Rectangle {
        id: phone
        width: 100
        height: 200
        x: root.width - width - 2
        y: root.desk - height
        radius: 16
        color: root.glass
        border { width: 2; color: root.metal }

        Rectangle {
            anchors.horizontalCenter: parent.horizontalCenter
            y: 10
            width: 6
            height: 6
            radius: 3
            color: root.metal
        }
        Column {
            anchors { left: parent.left; right: parent.right; bottom: parent.bottom; margins: 14 }
            visible: line.connected && root.charge >= 0
            spacing: 4
            Reading {
                text: root.charge + "%"
                font.pixelSize: 28
            }
            Rectangle {
                width: parent.width
                height: 4
                radius: 2
                color: root.metal
                Rectangle {
                    width: parent.width * Math.max(0, root.charge) / 100
                    height: 4
                    radius: 2
                    color: root.charging ? "#d4f25a" : root.glassText
                }
            }
        }
    }

    LinkMark {
        id: line
        anchors { left: screen.right; right: phone.left; leftMargin: 22; rightMargin: 8 }
        y: root.desk - 64
    }
    Reading {
        anchors { horizontalCenter: line.horizontalCenter; bottom: line.top; bottomMargin: 6 }
        color: Kirigami.Theme.disabledTextColor
        text: line.label
    }
}
