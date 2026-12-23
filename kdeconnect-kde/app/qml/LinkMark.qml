/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

import QtQuick
import org.kde.kirigami as Kirigami

// The line between phone and laptop: solid on Wi-Fi, dotted on Bluetooth, broken out of reach.
Canvas {
    id: root

    // Provider names from the device, for example ["LAN", "bluetooth"]
    property list<string> links: []
    readonly property bool bluetooth: links.some(name => name.toLowerCase() === "bluetooth")
    readonly property bool network: links.some(name => name.toLowerCase() !== "bluetooth")
    readonly property bool connected: links.length > 0
    readonly property string label: network && bluetooth ? i18nc("@info connection", "Wi-Fi + Bluetooth")
        : network ? i18nc("@info connection", "Wi-Fi")
        : bluetooth ? i18nc("@info connection", "Bluetooth")
        : i18nc("@info connection", "Out of reach")
    property color live: Kirigami.Theme.linkColor
    property color idle: Kirigami.Theme.disabledTextColor
    property real reach: connected ? 1 : 0 // how far the line has been drawn

    implicitWidth: 28
    implicitHeight: 12

    Behavior on reach {
        NumberAnimation { duration: Kirigami.Units.longDuration * 2; easing.type: Easing.OutQuint }
    }
    onLinksChanged: requestPaint()
    onReachChanged: requestPaint()
    onLiveChanged: requestPaint()
    onIdleChanged: requestPaint()

    onPaint: {
        const c = getContext("2d");
        c.reset();
        const y = height / 2, a = 4, b = width - 4;
        const stroke = (from, to) => { c.beginPath(); c.moveTo(from, y); c.lineTo(to, y); c.stroke(); };
        const dot = x => { c.beginPath(); c.arc(x, y, 4, 0, 2 * Math.PI); c.fill(); };
        c.lineCap = "round";
        c.lineWidth = 2.5;
        if (!connected) {
            c.strokeStyle = idle;
            stroke(a, a + (b - a) * 0.28);
            stroke(b - (b - a) * 0.28, b);
            return;
        }
        c.strokeStyle = live;
        c.fillStyle = live;
        const end = a + (b - a) * reach;
        if (network) {
            stroke(a, end);
        } else {
            for (let x = a + 8; x < end - 4; x += 8) {
                c.beginPath(); c.arc(x, y, 1.7, 0, 2 * Math.PI); c.fill();
            }
        }
        dot(a);
        if (reach > 0.95) {
            dot(b);
        }
    }
}
