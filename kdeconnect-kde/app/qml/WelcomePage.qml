/*
 * SPDX-FileCopyrightText: 2024 Darshan Phaldesai <dev.darshanphaldesai@gmail.org>
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

import QtQuick
import QtQuick.Controls as Controls
import QtQuick.Layouts
import org.kde.kirigami as Kirigami
import org.kde.kdeconnect

Kirigami.ScrollablePage {
    id: root
    title: i18nc("@title", "Link a phone")

    ColumnLayout {
        spacing: 24

        DBusProperty {
            id: announcedName
            object: DaemonDbusInterface
            read: "announcedName"
            defaultValue: ""
        }

        LinkScene {
            Layout.fillWidth: true
            Layout.maximumWidth: 640
            Layout.topMargin: 24
            Layout.alignment: Qt.AlignHCenter
            laptopName: announcedName.value ?? ""
            phoneName: i18n("No phone")
        }

        Controls.Label {
            text: i18nc("@info", "Open Remote It Up on the phone, on the same Wi-Fi or hotspot as this laptop. It shows up in the list, ready to pair.")
            wrapMode: Text.WordWrap
            Layout.fillWidth: true
            Layout.maximumWidth: 640
            Layout.alignment: Qt.AlignHCenter
        }
    }
}
