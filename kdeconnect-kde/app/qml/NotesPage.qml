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

/** The notes copied from Edge Notes on the phone. */
Kirigami.Page {
    id: root

    /** The note that is open, "todo" for the tasks of all notes, or empty */
    property string selected: ""
    readonly property bool tasks: selected === "todo"
    property var note: ({})
    readonly property bool wide: width > 640
    readonly property color accent: Kirigami.Theme.highlightColor

    title: "Notes"
    padding: 0

    function open(key) {
        selected = key;
        todos.tidy();
        refresh();
        // Once the header has its new height
        Qt.callLater(() => reader.positionViewAtBeginning());
    }
    function refresh() {
        const fresh = selected && !tasks ? library.note(selected) : {};
        if (selected && !tasks && !fresh.key) {
            // It went into the diary, or its folder was deleted
            selected = "";
        }
        // The same note again would stop the player
        if (fresh.revision !== note.revision || fresh.key !== note.key || String(fresh.audio) !== String(note.audio) || fresh.onPhone !== note.onPhone) {
            note = fresh;
        }
    }
    function openFirst() {
        if (selected === "" && wide && library.count > 0) {
            open(library.keyAt(0));
        }
    }
    function statusText(status) {
        switch (status) {
        case "working": return "Still being written on the phone";
        case "no_summary": return "No summary yet: the phone needs a summary model";
        case "no_text": return "Not transcribed yet: the phone needs a speech model";
        case "failed": return "The phone could not finish this note";
        default: return "";
        }
    }
    Component.onCompleted: selected ? open(selected) : openFirst()
    onWideChanged: openFirst()

    actions: [
        Kirigami.Action {
            text: "All notes"
            icon.name: "go-previous"
            visible: !root.wide && root.selected !== ""
            onTriggered: root.selected = ""
        },
        Kirigami.Action {
            text: "Show the files"
            icon.name: "folder-open"
            visible: root.selected !== "" && !root.tasks
            onTriggered: library.openFolder(root.selected)
        }
    ]

    NotesLibrary {
        id: library
        onReloaded: {
            root.refresh();
            root.openFirst();
        }
    }
    NotesTodos {
        id: todos
    }
    MediaPlayer {
        id: player
        source: root.note.audio ?? ""
        audioOutput: AudioOutput {}
    }

    RowLayout {
        anchors.fill: parent
        spacing: 0

        ColumnLayout {
            visible: root.wide || root.selected === ""
            Layout.fillHeight: true
            Layout.fillWidth: !root.wide
            Layout.preferredWidth: root.wide ? 300 : -1
            Layout.maximumWidth: root.wide ? 300 : -1
            spacing: 0

            Kirigami.SearchField {
                Layout.fillWidth: true
                Layout.margins: 12
                placeholderText: "Search"
                visible: library.total > 0
                onTextChanged: library.query = text
            }
            QQC2.Label {
                Layout.fillWidth: true
                Layout.leftMargin: 16
                Layout.rightMargin: 16
                Layout.bottomMargin: 8
                visible: text !== "" && library.total > 0
                wrapMode: Text.WordWrap
                color: Kirigami.Theme.disabledTextColor
                text: library.state === "copying" ? "Copying, " + library.waiting + " to go"
                    : library.state === "missing" ? "Edge Notes on the phone is missing or too old"
                    : library.state === "denied" ? "Edge Notes did not let Remote It Up read the notes"
                    : library.state === "failed" ? "The last copy did not finish. It tries again when the phone connects."
                    : ""
            }
            QQC2.ItemDelegate {
                id: tasksRow
                Layout.fillWidth: true
                visible: todos.total > 0
                leftPadding: 16
                rightPadding: 16
                topPadding: 10
                bottomPadding: 10
                text: "To do"
                highlighted: root.tasks
                Accessible.description: todos.open + " left"
                onClicked: root.open("todo")
                background: Rectangle {
                    anchors { fill: parent; leftMargin: 6; rightMargin: 6 }
                    radius: 10
                    color: tasksRow.highlighted || tasksRow.hovered ? Kirigami.Theme.alternateBackgroundColor : "transparent"
                    border.width: tasksRow.visualFocus ? 2 : 0
                    border.color: Kirigami.Theme.textColor
                }
                contentItem: RowLayout {
                    QQC2.Label {
                        Layout.fillWidth: true
                        text: tasksRow.text
                        font.weight: Font.Medium
                    }
                    QQC2.Label {
                        text: todos.open > 0 ? todos.open : "All done"
                        color: Kirigami.Theme.disabledTextColor
                    }
                }
            }
            QQC2.ScrollView {
                Layout.fillWidth: true
                Layout.fillHeight: true
                visible: library.total > 0
                QQC2.ScrollBar.horizontal.policy: QQC2.ScrollBar.AlwaysOff
                ListView {
                    id: list
                    clip: true
                    model: library
                    activeFocusOnTab: true
                    section.property: "day"
                    section.delegate: QQC2.Label {
                        required property string section
                        width: ListView.view.width
                        leftPadding: 16
                        topPadding: 12
                        bottomPadding: 4
                        text: section
                        color: Kirigami.Theme.disabledTextColor
                    }
                    delegate: QQC2.ItemDelegate {
                        id: row
                        required property string key
                        required property string title
                        required property string when
                        required property string length
                        required property string excerpt
                        required property string status
                        required property bool onPhone
                        width: ListView.view.width
                        leftPadding: 16
                        rightPadding: 16
                        topPadding: 8
                        bottomPadding: 8
                        text: title
                        highlighted: root.selected === key
                        onClicked: root.open(key)
                        background: Rectangle {
                            anchors { fill: parent; leftMargin: 6; rightMargin: 6 }
                            radius: 10
                            color: row.highlighted || row.hovered ? Kirigami.Theme.alternateBackgroundColor : "transparent"
                            border.width: row.visualFocus ? 2 : 0
                            border.color: Kirigami.Theme.textColor
                        }
                        contentItem: ColumnLayout {
                            spacing: 2
                            RowLayout {
                                spacing: 8
                                QQC2.Label {
                                    Layout.fillWidth: true
                                    text: row.title
                                    font.weight: Font.Medium
                                    elide: Text.ElideRight
                                    textFormat: Text.PlainText
                                }
                                QQC2.Label {
                                    text: row.when
                                    color: Kirigami.Theme.disabledTextColor
                                }
                            }
                            QQC2.Label {
                                Layout.fillWidth: true
                                text: row.status === "working" ? "Still being written" : (row.excerpt || row.length)
                                color: Kirigami.Theme.disabledTextColor
                                elide: Text.ElideRight
                                textFormat: Text.PlainText
                            }
                        }
                    }
                }
            }
            QQC2.Label {
                visible: library.total > 0 && library.count === 0
                Layout.fillWidth: true
                Layout.fillHeight: true
                horizontalAlignment: Text.AlignHCenter
                text: "No note has these words"
                color: Kirigami.Theme.disabledTextColor
            }
            Item {
                visible: library.total === 0
                Layout.fillHeight: true
                Layout.fillWidth: true
            }
        }
        Kirigami.Separator {
            visible: root.wide && library.total > 0
            Layout.fillHeight: true
        }

        QQC2.ScrollView {
            visible: root.tasks
            Layout.fillWidth: true
            Layout.fillHeight: true
            QQC2.ScrollBar.horizontal.policy: QQC2.ScrollBar.AlwaysOff
            ListView {
                id: taskList
                readonly property real column: Math.min(width - 48, 680)
                readonly property real edge: (width - column) / 2
                clip: true
                model: todos
                activeFocusOnTab: true
                footer: Item { height: 32 }
                header: RowLayout {
                    x: taskList.edge
                    width: taskList.column
                    height: 84
                    QQC2.Label {
                        Layout.fillWidth: true
                        text: "To do"
                        font.pointSize: Kirigami.Theme.defaultFont.pointSize * 1.7
                        font.weight: Font.Medium
                    }
                    QQC2.CheckBox {
                        visible: todos.open < todos.total
                        text: "Show done"
                        checked: todos.showDone
                        onToggled: {
                            todos.showDone = checked;
                            todos.tidy();
                        }
                    }
                }
                section.property: "key"
                section.delegate: QQC2.ItemDelegate {
                    id: from
                    required property string section
                    width: ListView.view.width
                    leftInset: taskList.edge - 12
                    rightInset: taskList.edge - 12
                    leftPadding: taskList.edge
                    rightPadding: taskList.edge
                    topPadding: 12
                    bottomPadding: 6
                    text: library.titleOf(section)
                    Accessible.description: "Opens the note"
                    onClicked: root.open(section)
                    background: null
                    contentItem: QQC2.Label {
                        text: from.text
                        textFormat: Text.PlainText
                        elide: Text.ElideRight
                        font.underline: from.hovered || from.visualFocus
                        color: Kirigami.Theme.disabledTextColor
                    }
                }
                delegate: QQC2.CheckDelegate {
                    id: task
                    required property int index
                    required property bool done
                    required property var model
                    width: ListView.view.width
                    leftInset: taskList.edge - 12
                    rightInset: taskList.edge - 12
                    leftPadding: taskList.edge
                    rightPadding: taskList.edge
                    topPadding: 8
                    bottomPadding: 8
                    text: model.text
                    checked: done
                    onClicked: {
                        todos.setDone(index, !done);
                        // A click cuts the binding
                        checked = Qt.binding(() => done);
                    }
                    background: Rectangle {
                        radius: 10
                        color: task.hovered ? Kirigami.Theme.alternateBackgroundColor : "transparent"
                        border.width: task.visualFocus ? 2 : 0
                        border.color: Kirigami.Theme.textColor
                    }
                    indicator: Rectangle {
                        x: taskList.edge
                        y: task.topPadding + 1
                        width: 18
                        height: 18
                        radius: 6
                        color: task.done ? root.accent : "transparent"
                        border.width: task.done ? 0 : 1.5
                        border.color: Kirigami.Theme.disabledTextColor
                        Kirigami.Icon {
                            anchors { fill: parent; margins: 2 }
                            visible: task.done
                            source: "checkmark"
                            isMask: true
                            color: Kirigami.Theme.highlightedTextColor
                        }
                    }
                    contentItem: QQC2.Label {
                        leftPadding: 30
                        text: task.text
                        textFormat: Text.PlainText
                        wrapMode: Text.WordWrap
                        font.strikeout: task.done
                        color: task.done ? Kirigami.Theme.disabledTextColor : Kirigami.Theme.textColor
                    }
                }
                QQC2.Label {
                    anchors.centerIn: parent
                    visible: taskList.count === 0
                    text: "All done"
                    color: Kirigami.Theme.disabledTextColor
                }
            }
        }
        ColumnLayout {
            visible: root.selected !== "" && !root.tasks
            Layout.fillWidth: true
            Layout.fillHeight: true
            spacing: 0

            QQC2.ScrollView {
                Layout.fillWidth: true
                Layout.fillHeight: true
                QQC2.ScrollBar.horizontal.policy: QQC2.ScrollBar.AlwaysOff
                ListView {
                    id: reader
                    readonly property real column: Math.min(width - 48, 680)
                    readonly property real edge: (width - column) / 2
                    clip: true
                    model: root.note.segments ?? []
                    footer: Item { height: 32 }
                    onContentHeightChanged: if (settling.running) positionViewAtBeginning()
                    Timer {
                        id: settling
                        interval: 300
                    }
                    onModelChanged: settling.restart()
                    header: ColumnLayout {
                        x: reader.edge
                        width: reader.column
                        spacing: 0
                        Kirigami.SelectableLabel {
                            Layout.fillWidth: true
                            Layout.topMargin: 24
                            text: root.note.title ?? ""
                            textFormat: Text.PlainText
                            font.pointSize: Kirigami.Theme.defaultFont.pointSize * 1.7
                            font.weight: Font.Medium
                        }
                        QQC2.Label {
                            Layout.fillWidth: true
                            Layout.topMargin: 4
                            wrapMode: Text.WordWrap
                            color: Kirigami.Theme.disabledTextColor
                            text: (root.note.when ?? "") + " · " + library.clock(root.note.durationMs ?? 0) + " long"
                                + (root.note.onPhone === false ? ". Deleted on the phone" : "")
                        }
                        QQC2.Label {
                            Layout.fillWidth: true
                            Layout.topMargin: 16
                            visible: text !== ""
                            wrapMode: Text.WordWrap
                            text: root.statusText(root.note.status)
                        }
                        Kirigami.SelectableLabel {
                            Layout.fillWidth: true
                            Layout.topMargin: 20
                            visible: text !== ""
                            text: root.note.summary ?? ""
                            textFormat: Text.MarkdownText
                            wrapMode: Text.WordWrap
                        }
                        QQC2.Label {
                            Layout.topMargin: 28
                            Layout.bottomMargin: 8
                            visible: reader.count > 0
                            text: "Transcript"
                            font.pointSize: Kirigami.Theme.defaultFont.pointSize * 1.25
                            font.weight: Font.Medium
                        }
                    }
                    delegate: QQC2.ItemDelegate {
                        id: line
                        required property var modelData
                        readonly property bool current: player.playbackState !== MediaPlayer.StoppedState && player.position >= modelData.start && player.position < modelData.end
                        // The view decides on x, so the column is made with padding
                        width: ListView.view.width
                        leftInset: reader.edge - 12
                        rightInset: reader.edge - 12
                        leftPadding: reader.edge
                        rightPadding: reader.edge
                        topPadding: 8
                        bottomPadding: 8
                        hoverEnabled: playerBar.visible
                        text: modelData.text
                        Accessible.description: "Plays the recording from here"
                        onClicked: if (playerBar.visible) {
                            // A stopped player forgets where it was told to start
                            player.play();
                            player.position = modelData.start;
                        }
                        background: Rectangle {
                            radius: 10
                            color: line.current || line.hovered ? Kirigami.Theme.alternateBackgroundColor : "transparent"
                            border.width: line.visualFocus ? 2 : 0
                            border.color: Kirigami.Theme.textColor
                            Rectangle {
                                visible: line.current
                                width: 3
                                radius: 1.5
                                color: root.accent
                                anchors { left: parent.left; top: parent.top; bottom: parent.bottom; topMargin: 8; bottomMargin: 8 }
                            }
                        }
                        contentItem: ColumnLayout {
                            spacing: 2
                            RowLayout {
                                spacing: 8
                                QQC2.Label {
                                    text: line.modelData.speaker || "Unknown"
                                    font.weight: Font.Medium
                                    textFormat: Text.PlainText
                                }
                                QQC2.Label {
                                    text: library.clock(line.modelData.start)
                                    color: Kirigami.Theme.disabledTextColor
                                    font.family: "IBM Plex Mono"
                                    font.pointSize: Kirigami.Theme.smallFont.pointSize
                                }
                            }
                            QQC2.Label {
                                Layout.fillWidth: true
                                text: line.modelData.text
                                textFormat: Text.PlainText
                                wrapMode: Text.WordWrap
                            }
                        }
                    }
                }
            }

            Kirigami.Separator {
                visible: playerBar.visible
                Layout.fillWidth: true
            }
            RowLayout {
                id: playerBar
                visible: String(root.note.audio ?? "") !== ""
                Layout.fillWidth: true
                Layout.margins: 12
                spacing: 12
                QQC2.RoundButton {
                    readonly property bool playing: player.playbackState === MediaPlayer.PlayingState
                    icon.name: playing ? "media-playback-pause" : "media-playback-start"
                    Accessible.name: playing ? "Pause" : "Play"
                    onClicked: playing ? player.pause() : player.play()
                }
                QQC2.Label {
                    text: library.clock(player.position)
                    font.family: "IBM Plex Mono"
                }
                QQC2.Slider {
                    Layout.fillWidth: true
                    to: Math.max(1, player.duration)
                    value: player.position
                    Accessible.name: "Position in the recording"
                    onMoved: player.position = value
                }
                QQC2.Label {
                    text: library.clock(player.duration)
                    font.family: "IBM Plex Mono"
                }
            }
        }
    }

    Kirigami.PlaceholderMessage {
        anchors.centerIn: parent
        width: Math.min(parent.width - 48, 420)
        visible: library.total === 0
        text: library.state === "copying" ? "Copying your notes"
            : library.state === "missing" ? "Edge Notes is missing or too old"
            : "No notes here yet"
        explanation: library.state === "missing" ? "Update Edge Notes on the phone, then connect it again."
            : library.state === "denied" ? "Edge Notes did not let Remote It Up read the notes."
            : "Notes from Edge Notes are copied here when your phone connects. The diary stays on the phone."
    }
}
