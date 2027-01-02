// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only

import Atk from 'gi://Atk';
import Clutter from 'gi://Clutter';
import GLib from 'gi://GLib';
import GObject from 'gi://GObject';
import Pango from 'gi://Pango';
import Shell from 'gi://Shell';
import St from 'gi://St';

import {length, when} from './notes.js';
import {BatteryRing} from './ring.js';

const APP = 'org.kde.kdeconnect.app.desktop';
const FLASH_MS = 2500;

const column = params => new St.BoxLayout({orientation: Clutter.Orientation.VERTICAL, ...params});

function label(styleClass, params = {}) {
    const actor = new St.Label({style_class: styleClass, y_align: Clutter.ActorAlign.CENTER, ...params});
    actor.clutter_text.ellipsize = Pango.EllipsizeMode.END;
    return actor;
}

/** Laptop, link, phone: solid on Wi-Fi, dotted on Bluetooth, broken out of reach. As in the app. */
const LinkLine = GObject.registerClass(
class RiuLinkLine extends St.DrawingArea {
    constructor() {
        super({style_class: 'riu-link', x_expand: true});
        this._links = [];
    }

    setLinks(links) {
        this._links = links;
        this.queue_repaint();
    }

    vfunc_repaint() {
        const cr = this.get_context();
        const [width, height] = this.get_surface_size();
        const {scaleFactor} = St.ThemeContext.get_for_stage(global.stage);
        const color = this.get_theme_node().get_foreground_color();
        const [y, dot] = [height / 2, 3 * scaleFactor];
        cr.setSourceRGBA(color.red / 255, color.green / 255, color.blue / 255, color.alpha / 255);
        cr.setLineWidth(2 * scaleFactor);
        if (this._links.length === 0)
            cr.setDash([14 * scaleFactor, 12 * scaleFactor], 0);
        else if (!this._links.includes('wifi'))
            cr.setDash([2 * scaleFactor, 5 * scaleFactor], 0);
        cr.moveTo(dot * 2, y);
        cr.lineTo(width - dot * 2, y);
        cr.stroke();
        if (this._links.length > 0) {
            for (const x of [dot, width - dot]) {
                cr.arc(x, y, dot, 0, 2 * Math.PI);
                cr.fill();
            }
        }
        cr.$dispose();
    }
});

/** A button with an icon and a line or two of text, optionally with smaller ones joined to its end. */
const Pill = GObject.registerClass(
class RiuPill extends St.BoxLayout {
    constructor({title, subtitle = '', icon, onClick, extras = []}) {
        super({style_class: 'riu-pill', x_expand: true});
        this._subtitleText = subtitle;
        this._flash = 0;

        const content = new St.BoxLayout({style_class: 'riu-pill-content', x_expand: true, x_align: Clutter.ActorAlign.FILL});
        content.add_child(new St.Icon({icon_name: icon, style_class: 'riu-pill-icon', y_align: Clutter.ActorAlign.CENTER}));
        const text = column({y_align: Clutter.ActorAlign.CENTER, x_expand: true});
        this._title = label('riu-pill-title', {text: title});
        this._subtitle = label('riu-pill-subtitle', {text: subtitle, visible: subtitle !== ''});
        text.add_child(this._title);
        text.add_child(this._subtitle);
        content.add_child(text);
        this._main = new St.Button({
            style_class: extras.length > 0 ? 'riu-pill-main riu-split' : 'riu-pill-main',
            child: content, x_expand: true, can_focus: true, accessible_name: title,
        });
        this._main.connect('clicked', () => onClick());
        this.add_child(this._main);
        extras.forEach((extra, i) => {
            const button = new St.Button({
                style_class: i === extras.length - 1 ? 'riu-pill-extra riu-last' : 'riu-pill-extra',
                can_focus: true, accessible_name: extra.name,
                child: new St.Icon({icon_name: extra.icon, style_class: 'riu-pill-icon'}),
            });
            button.connect('clicked', () => extra.onClick());
            this.add_child(button);
        });
        this.connect('destroy', () => this._endFlash());
    }

    setOn(on) {
        if (on)
            this.add_style_class_name('on');
        else
            this.remove_style_class_name('on');
    }

    setText(title, subtitle) {
        this._title.text = title;
        this._main.accessible_name = subtitle ? `${title}, ${subtitle}` : title;
        this._subtitleText = subtitle;
        if (!this._flash)
            this._showSubtitle(subtitle);
    }

    /** Says for a moment what came of a click. */
    flash(text) {
        this._endFlash();
        this._showSubtitle(text);
        this._flash = GLib.timeout_add(GLib.PRIORITY_DEFAULT, FLASH_MS, () => {
            this._flash = 0;
            this._showSubtitle(this._subtitleText);
            return GLib.SOURCE_REMOVE;
        });
    }

    _endFlash() {
        if (this._flash)
            GLib.source_remove(this._flash);
        this._flash = 0;
    }

    _showSubtitle(text) {
        this._subtitle.text = text;
        this._subtitle.visible = text !== '';
    }
});

const NotificationRow = GObject.registerClass(
class RiuNotificationRow extends St.BoxLayout {
    constructor({app, title, text, dismissable}, onDismiss) {
        super({style_class: 'riu-notification', x_expand: true, reactive: true});
        const words = column({x_expand: true, y_align: Clutter.ActorAlign.CENTER});
        words.add_child(label('riu-notification-app', {text: app}));
        // Senders can put line breaks in both
        const oneLine = s => s.replace(/\s+/g, ' ').trim();
        words.add_child(label('riu-notification-title', {text: oneLine(title)}));
        if (oneLine(text))
            words.add_child(label('riu-notification-text', {text: oneLine(text)}));
        this.add_child(words);
        if (dismissable) {
            const close = new St.Button({
                style_class: 'riu-round', can_focus: true, y_align: Clutter.ActorAlign.CENTER,
                accessible_name: `Dismiss ${app}`,
                child: new St.Icon({icon_name: 'window-close-symbolic', style_class: 'riu-pill-icon'}),
            });
            close.connect('clicked', onDismiss);
            this.add_child(close);
        }
    }
});

/** One sheet of glass: the outer actor carries the blurred wallpaper, the inner one the tint. */
const Pane = GObject.registerClass(
class RiuPane extends St.Bin {
    constructor(...children) {
        super({style_class: 'riu-glass', reactive: true, x_expand: true});
        const box = column({style_class: 'riu-pane', x_expand: true});
        children.forEach(child => box.add_child(child));
        this.set_child(box);
    }
});

/** Panes below each other, in front of one blurred picture of the wallpaper */
const Column = GObject.registerClass(
class RiuColumn extends St.BoxLayout {
    constructor() {
        super({style_class: 'riu-backdrop', orientation: Clutter.Orientation.VERTICAL});
    }

    /** Puts the blurred wallpaper, one picture as big as the whole column, behind each pane. */
    setBackdrop(uri) {
        if (uri)
            this.remove_style_class_name('riu-plain');
        else
            this.add_style_class_name('riu-plain');
        const {scaleFactor} = St.ThemeContext.get_for_stage(global.stage);
        const px = v => `${Math.round(v / scaleFactor)}px`;
        for (const pane of this.get_children()) {
            pane.set_style(uri ? `background-image: url("${uri}"); background-position: 0px ${px(-pane.y)}; ` +
                `background-size: ${px(this.width)} ${px(this.height)};` : null);
        }
    }
});

const TodoRow = GObject.registerClass(
class RiuTodoRow extends St.Button {
    constructor({id, text}, notes) {
        const row = new St.BoxLayout({style_class: 'riu-todo', x_expand: true, x_align: Clutter.ActorAlign.FILL});
        super({style_class: 'riu-note', can_focus: true, x_expand: true, child: row,
            accessible_name: text, accessible_role: Atk.Role.CHECK_BOX});
        this._box = new St.Bin({style_class: 'riu-check', y_align: Clutter.ActorAlign.CENTER,
            child: new St.Icon({icon_name: 'object-select-symbolic', style_class: 'riu-check-icon'})});
        this._words = label('riu-todo-text', {text, x_expand: true});
        row.add_child(this._box);
        row.add_child(this._words);
        this._show(notes.state.ticked.has(id));
        this.connect('clicked', () => this._show(notes.tick(id)));
    }

    _show(done) {
        this[done ? 'add_style_pseudo_class' : 'remove_style_pseudo_class']('checked');
        this._box.child.opacity = done ? 255 : 0;
        this[done ? 'add_accessible_state' : 'remove_accessible_state'](Atk.StateType.CHECKED);
    }
});

export const NotesPanel = GObject.registerClass(
class RiuNotesPanel extends Column {
    /** @param notes where the state comes from; it calls update() */
    constructor(notes) {
        super();
        this._notes = notes;
        const todos = this._list('To do', 'All tasks', 'todo');
        this._todos = todos.pane;
        this._left = todos.aside;
        this._todoRows = todos.rows;
        const list = this._list('Notes', 'All notes');
        this._progress = list.aside;
        this._rows = list.rows;
        this.update(notes.state);
    }

    /** A pane with a heading that opens the app, and rows */
    _list(name, tip, key) {
        const title = new St.BoxLayout({x_expand: true, x_align: Clutter.ActorAlign.FILL});
        title.add_child(label('riu-heading', {text: name, x_expand: true}));
        const aside = label('riu-route');
        title.add_child(aside);
        const all = new St.Button({style_class: 'riu-note', can_focus: true, x_expand: true, child: title, accessible_name: tip});
        all.connect('clicked', () => this._open(key));
        const rows = column({style_class: 'riu-note-rows'});
        const box = column({style_class: 'riu-notes'});
        box.add_child(all);
        box.add_child(rows);
        const pane = new Pane(box);
        pane.child.add_style_class_name('riu-notes-pane');
        this.add_child(pane);
        return {pane, aside, rows};
    }

    /** Leaves the tasks out if they do not fit. Returns the height, or 0 if even the notes do not fit. */
    fit(room) {
        const height = () => this.get_preferred_height(-1)[1];
        this._todos.visible = this._todoRows.get_n_children() > 0;
        if (this._todos.visible && height() > room)
            this._todos.visible = false;
        return height() > room ? 0 : height();
    }

    update({state, waiting, notes, left, todos}) {
        this._left.text = left > todos.length ? `${left} left` : '';
        this._todoRows.destroy_all_children();
        todos.forEach(todo => this._todoRows.add_child(new TodoRow(todo, this._notes)));
        this._todos.visible = todos.length > 0;
        this._progress.text = state === 'copying' ? `Copying ${waiting}` : '';
        this._rows.destroy_all_children();
        for (const note of notes) {
            const words = column({x_expand: true, x_align: Clutter.ActorAlign.FILL});
            words.add_child(label('riu-notification-title', {text: note.title.replace(/\s+/g, ' ').trim()}));
            words.add_child(label('riu-notification-text', {
                text: `${when(note.createdAt, {twelve: this._notes.twelve})}, ${note.working ? 'still being written' : length(note.durationMs)}`,
            }));
            const row = new St.Button({style_class: 'riu-note', can_focus: true, x_expand: true, child: words, accessible_name: note.title});
            row.connect('clicked', () => this._open(note.key));
            this._rows.add_child(row);
        }
        if (notes.length === 0) {
            this._rows.add_child(label('riu-empty', {
                text: state === 'missing' ? 'Update Edge Notes on the phone'
                    : state === 'denied' ? 'Edge Notes refused access'
                        : 'None copied yet',
            }));
        }
    }

    _open(key) {
        try {
            this._notes.open(key);
        } catch (e) {
            console.warn(`Remote It Up: ${e.message}`);
        }
    }
});

export const PhonePanel = GObject.registerClass(
class RiuPhonePanel extends Column {
    /**
     * @param phone where state and actions come from; it calls update()
     * @param switchAway called with true or false
     */
    constructor(phone, switchAway) {
        super();
        this._phone = phone;
        this._camera = 'back';

        this._name = label('riu-name');
        const open = new St.Button({
            style_class: 'riu-round', can_focus: true, y_align: Clutter.ActorAlign.CENTER, accessible_name: 'Open Remote It Up',
            child: new St.Icon({icon_name: 'view-app-grid-symbolic', style_class: 'riu-pill-icon'}),
        });
        open.connect('clicked', () => Shell.AppSystem.get_default().lookup_app(APP)?.activate());

        this._route = label('riu-route');
        this._charging = label('riu-route', {text: 'Charging'});

        const facts = column({x_expand: true, y_align: Clutter.ActorAlign.CENTER});
        facts.add_child(this._name);
        facts.add_child(this._route);
        facts.add_child(this._charging);
        this._ring = new BatteryRing();
        this._chargeText = label('riu-charge-text', {x_align: Clutter.ActorAlign.CENTER});
        this._battery = new St.Widget({layout_manager: new Clutter.BinLayout()});
        this._battery.add_child(this._ring);
        this._battery.add_child(this._chargeText);
        const top = new St.BoxLayout({style_class: 'riu-phone'});
        top.add_child(this._battery);
        top.add_child(facts);
        this._line = new LinkLine();
        this._line.y_align = Clutter.ActorAlign.CENTER;
        const bottom = new St.BoxLayout({style_class: 'riu-bottom'});
        bottom.add_child(this._line);
        bottom.add_child(open);
        this.add_child(new Pane(top, bottom));

        this._screen = new Pill({
            title: 'See screen', icon: 'phone-symbolic',
            onClick: () => this._do(this._screen, () => phone.toggleMirror('screen')),
        });
        this._webcam = new Pill({
            title: 'Webcam', subtitle: 'Back', icon: 'camera-web-symbolic',
            onClick: () => this._do(this._webcam, () => phone.toggleMirror(this._webcamOn() ?? this._camera)),
            extras: [
                {name: 'Turn the picture', icon: 'object-rotate-right-symbolic', onClick: () => this._do(this._webcam, () => phone.turnCamera())},
                {name: 'Switch camera', icon: 'camera-switch-symbolic', onClick: () => this._switchCamera()},
                {name: 'See the camera', icon: 'view-reveal-symbolic', onClick: () => this._do(this._webcam, () => phone.openCamera())},
            ],
        });
        this._ringer = new Pill({
            title: 'Ring it', icon: 'audio-volume-high-symbolic',
            onClick: () => this._do(this._ringer, () => phone.ring(), () => 'Ringing'),
        });
        this._clipboard = new Pill({
            title: 'Clipboard', icon: 'edit-copy-symbolic',
            onClick: () => this._do(this._clipboard, () => phone.sendClipboard(), () => 'Sent'),
        });
        this._files = new Pill({
            title: 'Send files', icon: 'document-send-symbolic',
            onClick: () => this._do(this._files, () => phone.sendFiles(),
                count => count === 0 ? '' : count === 1 ? 'Sending 1 file' : `Sending ${count} files`),
        });
        this._onScreen = new Pill({
            title: 'Phone is on this screen', subtitle: 'Stop', icon: 'video-display-symbolic',
            onClick: () => this._do(this._onScreen, () => phone.stopScreen()),
        });
        this._onScreen.setOn(true);
        const actions = column({style_class: 'riu-actions'});
        actions.add_child(this._onScreen);
        for (const pills of [[this._screen, this._ringer], [this._webcam], [this._clipboard, this._files]]) {
            const row = new St.BoxLayout({style_class: 'riu-row'});
            row.layout_manager.homogeneous = true;
            pills.forEach(pill => row.add_child(pill));
            actions.add_child(row);
        }
        this._actions = new Pane(actions);
        this.add_child(this._actions);

        this._away = new Pill({title: 'Away', icon: 'network-server-symbolic', onClick: () => switchAway(!this._awayOn)});
        const away = column({style_class: 'riu-actions'});
        away.add_child(this._away);
        this._awayPane = new Pane(away);
        this.add_child(this._awayPane);
        this.updateAway(null);

        this._notifications = column({style_class: 'riu-notifications'});
        this._inbox = new Pane(this._notifications);
        this.add_child(this._inbox);

        this.update(phone.state);
    }

    /** Also shown while the phone is out of reach */
    updateAway(view) {
        this._awayOn = Boolean(view?.on);
        this._awayPane.visible = Boolean(view);
        this._away.setOn(this._awayOn);
        this._away.setText('Away', view?.text ?? '');
    }

    update(state) {
        const {reachable, name, links, charge, charging, mirror, onScreen, notifications} = state;
        this._name.text = name || 'No phone yet';
        this._route.text = !name ? 'Pair one in the app'
            : !reachable ? 'Out of reach'
                : links.map(l => l === 'wifi' ? 'Wi-Fi' : 'Bluetooth').join(' + ') || 'Connected';
        this._line.setLinks(reachable ? links : []);
        if (reachable)
            this.remove_style_class_name('away');
        else
            this.add_style_class_name('away');

        this._chargeText.text = charge >= 0 ? `${charge}%` : '--';
        this._charging.visible = charging && reachable;
        this._ring.setCharge(charge);
        // Out of reach it is only the last known level
        this._battery.opacity = reachable ? 255 : 120;

        this._screen.setOn(mirror.includes('screen'));
        this._screen.setText('See screen', mirror.includes('screen') ? 'On' : '');
        this._showWebcam();
        this._onScreen.visible = onScreen;

        this._actions.visible = reachable;
        this._inbox.visible = reachable;
        this._notifications.destroy_all_children();
        if (notifications.length === 0) {
            this._notifications.add_child(label('riu-empty', {text: 'No phone notifications'}));
            return;
        }
        this._notifications.add_child(label('riu-heading', {text: 'Notifications'}));
        notifications.forEach((n, i) => {
            const row = new NotificationRow(n,
                () => this._phone.dismiss(n.id).catch(e => console.warn(`Remote It Up: ${e.message}`)));
            if (i > 0)
                row.add_style_class_name('riu-ruled');
            this._notifications.add_child(row);
        });
    }

    _webcamOn() {
        return this._phone.state.mirror.find(mode => mode !== 'screen');
    }

    _showWebcam() {
        const on = this._webcamOn();
        this._camera = on ?? this._camera;
        this._webcam.setOn(Boolean(on));
        this._webcam.setText('Webcam', this._camera === 'back' ? 'Back' : 'Front');
    }

    _switchCamera() {
        const other = this._camera === 'back' ? 'front' : 'back';
        if (this._webcamOn()) {
            this._do(this._webcam, () => this._phone.switchCamera());
        } else {
            this._camera = other;
            this._showWebcam();
        }
    }

    async _do(pill, action, say = () => '') {
        let text;
        try {
            text = say(await action());
        } catch (e) {
            console.warn(`Remote It Up: ${e.message}`);
            text = 'Did not work';
        }
        // The panel may be gone by the time a file is chosen
        if (text && this._phone)
            pill.flash(text);
    }

    destroy() {
        this._phone = null;
        super.destroy();
    }
});
