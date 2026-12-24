// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only

import Clutter from 'gi://Clutter';
import GLib from 'gi://GLib';
import GObject from 'gi://GObject';
import Pango from 'gi://Pango';
import Shell from 'gi://Shell';
import St from 'gi://St';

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

/** A button like the ones in Quick Settings, optionally with a second part at its end. */
const Pill = GObject.registerClass(
class RiuPill extends St.BoxLayout {
    constructor({title, subtitle = '', icon, onClick, extra = null}) {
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
            style_class: extra ? 'riu-pill-main riu-split' : 'riu-pill-main',
            child: content, x_expand: true, can_focus: true, accessible_name: title,
        });
        this._main.connect('clicked', () => onClick());
        this.add_child(this._main);
        if (extra) {
            this._extra = new St.Button({
                style_class: 'riu-pill-extra', can_focus: true, accessible_name: extra.name,
                child: new St.Icon({icon_name: extra.icon, style_class: 'riu-pill-icon'}),
            });
            this._extra.connect('clicked', () => extra.onClick());
            this.add_child(this._extra);
        }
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

export const PhonePanel = GObject.registerClass(
class RiuPhonePanel extends St.Bin {
    /** @param phone where state and actions come from; it calls update() */
    constructor(phone) {
        // The outer actor carries the blurred wallpaper, the inner one the tint
        super({style_class: 'riu-backdrop', reactive: true});
        this._phone = phone;
        this._camera = 'back';

        const box = column({style_class: 'riu-panel'});
        this.set_child(box);

        const header = new St.BoxLayout({style_class: 'riu-header'});
        const names = column({x_expand: true, y_align: Clutter.ActorAlign.CENTER});
        this._name = label('riu-name');
        this._route = label('riu-route');
        names.add_child(this._name);
        names.add_child(this._route);
        header.add_child(names);
        this._battery = new St.BoxLayout({style_class: 'riu-battery', y_align: Clutter.ActorAlign.CENTER});
        this._batteryIcon = new St.Icon({style_class: 'riu-pill-icon', y_align: Clutter.ActorAlign.CENTER});
        this._batteryText = label('riu-battery-text');
        this._battery.add_child(this._batteryIcon);
        this._battery.add_child(this._batteryText);
        header.add_child(this._battery);
        const open = new St.Button({
            style_class: 'riu-round', can_focus: true, y_align: Clutter.ActorAlign.CENTER, accessible_name: 'Open Remote It Up',
            child: new St.Icon({icon_name: 'view-app-grid-symbolic', style_class: 'riu-pill-icon'}),
        });
        open.connect('clicked', () => Shell.AppSystem.get_default().lookup_app(APP)?.activate());
        header.add_child(open);
        box.add_child(header);

        this._line = new LinkLine();
        box.add_child(this._line);

        this._screen = new Pill({
            title: 'See screen', icon: 'phone-symbolic',
            onClick: () => this._do(this._screen, () => phone.toggleMirror('screen')),
        });
        this._webcam = new Pill({
            title: 'Webcam', subtitle: 'Back', icon: 'camera-web-symbolic',
            onClick: () => this._do(this._webcam, () => phone.toggleMirror(this._webcamOn() ?? this._camera)),
            extra: {name: 'Switch camera', icon: 'camera-switch-symbolic', onClick: () => this._switchCamera()},
        });
        this._ring = new Pill({
            title: 'Ring it', icon: 'audio-volume-high-symbolic',
            onClick: () => this._do(this._ring, () => phone.ring(), () => 'Ringing'),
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
        this._actions = column({style_class: 'riu-actions'});
        for (const pills of [[this._screen, this._webcam], [this._ring, this._clipboard], [this._files]]) {
            const row = new St.BoxLayout({style_class: 'riu-row'});
            row.layout_manager.homogeneous = true;
            pills.forEach(pill => row.add_child(pill));
            this._actions.add_child(row);
        }
        box.add_child(this._actions);

        this._notifications = column({style_class: 'riu-notifications'});
        box.add_child(this._notifications);

        this.update(phone.state);
    }

    update(state) {
        const {reachable, name, links, charge, charging, mirror, notifications} = state;
        this._name.text = name || 'No phone yet';
        this._route.text = !name ? 'Pair one in the app'
            : !reachable ? 'Out of reach'
                : links.map(l => l === 'wifi' ? 'Wi-Fi' : 'Bluetooth').join(' + ') || 'Connected';
        this._line.setLinks(reachable ? links : []);
        if (reachable)
            this.remove_style_class_name('away');
        else
            this.add_style_class_name('away');

        this._battery.visible = charge >= 0;
        this._batteryText.text = `${charge}%`;
        const level = Math.min(100, Math.max(0, Math.floor(charge / 10) * 10));
        this._batteryIcon.icon_name = level === 100 && charging ? 'battery-level-100-charged-symbolic'
            : `battery-level-${level}${charging ? '-charging' : ''}-symbolic`;

        this._screen.setOn(mirror.includes('screen'));
        this._screen.setText(mirror.includes('screen') ? 'Close screen' : 'See screen', '');
        this._showWebcam();

        this._actions.visible = reachable;
        this._notifications.visible = reachable;
        this._notifications.destroy_all_children();
        for (const n of notifications) {
            this._notifications.add_child(new NotificationRow(n,
                () => this._phone.dismiss(n.id).catch(e => console.warn(`Remote It Up: ${e.message}`))));
        }
        if (notifications.length === 0)
            this._notifications.add_child(label('riu-empty', {text: 'No phone notifications'}));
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
            this._do(this._webcam, () => this._phone.toggleMirror(other));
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
