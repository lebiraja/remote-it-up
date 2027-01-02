// SPDX-FileCopyrightText: 2027 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only

import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import GObject from 'gi://GObject';
import St from 'gi://St';

import * as PanelMenu from 'resource:///org/gnome/shell/ui/panelMenu.js';
import * as PopupMenu from 'resource:///org/gnome/shell/ui/popupMenu.js';

import {awaySwitch, awayView} from './awayview.js';

const SERVICE = 'org.kde.kdeconnect';
const PATH = '/modules/kdeconnect/away';
const IFACE = 'org.kde.kdeconnect.away';

/**
 * The sign in the top bar while Away is on (docs/away/protocol.md, section 3).
 * Reads only when the service says that something changed, and never starts it.
 */
export const AwayMenu = GObject.registerClass(
class RiuAwayMenu extends PanelMenu.Button {
    /** @param onSwitch gets what the switch on the panel shows */
    constructor(onSwitch) {
        super(0.5, 'Away');
        this._onSwitch = onSwitch;
        this._cancellable = new Gio.Cancellable();
        this._bus = Gio.DBus.session;
        this._clock = new Gio.Settings({schema_id: 'org.gnome.desktop.interface'});
        this._props = null;
        this._round = 0;

        this._icon = new St.Icon({style_class: 'system-status-icon'});
        this.add_child(this._icon);

        this._title = this._line();
        this._details = new PopupMenu.PopupMenuSection();
        this.menu.addMenuItem(this._details);
        this._what = this._line();
        this.menu.addMenuItem(new PopupMenu.PopupSeparatorMenuItem());
        this._items = {
            hangUp: this.menu.addAction('End this connection', () => this._send('hangUp'), 'call-stop-symbolic'),
            off: this.menu.addAction('Switch Away off',
                () => this.setEnabled(false), 'system-shutdown-symbolic'),
        };
        // The day in "since" may have changed since the last signal
        this.menu.connect('open-state-changed', (_menu, open) => open && this._show());

        this._signal = this._bus.signal_subscribe(SERVICE, IFACE, 'changed', PATH, null,
            Gio.DBusSignalFlags.NONE, () => this._read());
        this._watch = Gio.bus_watch_name_on_connection(this._bus, SERVICE, Gio.BusNameWatcherFlags.NONE,
            () => this._read(),
            () => {
                this._round++;
                this._props = null;
                this._show();
            });
        this._show();
    }

    destroy() {
        this._cancellable.cancel();
        this._bus.signal_unsubscribe(this._signal);
        Gio.bus_unwatch_name(this._watch);
        super.destroy();
    }

    setEnabled(on) {
        this._send('setEnabled', new GLib.Variant('(b)', [on]));
    }

    _line() {
        const item = new PopupMenu.PopupMenuItem('', {reactive: false, can_focus: false});
        item.label.clutter_text.line_wrap = true;
        this.menu.addMenuItem(item);
        return item;
    }

    _show() {
        this._onSwitch(awaySwitch(this._props));
        const view = awayView(this._props, {twelve: this._clock.get_string('clock-format') === '12h'});
        this.visible = Boolean(view);
        if (!view) {
            this.menu.close();
            return;
        }
        this._icon.icon_name = view.icon;
        if (view.level === 'open')
            this._icon.add_style_class_name('riu-away-open');
        else
            this._icon.remove_style_class_name('riu-away-open');
        this.accessible_name = view.title;
        this._title.label.text = view.title;
        this._details.removeAll();
        for (const text of view.detail)
            this._details.addMenuItem(new PopupMenu.PopupMenuItem(text, {reactive: false, can_focus: false}));
        this._what.label.text = view.what;
        for (const [name, item] of Object.entries(this._items))
            item.visible = view.items.includes(name);
    }

    /** The last read wins. A service without Away answers with an error, which hides the sign. */
    _read() {
        const round = ++this._round;
        this._bus.call(SERVICE, PATH, 'org.freedesktop.DBus.Properties', 'GetAll', new GLib.Variant('(s)', [IFACE]),
            null, Gio.DBusCallFlags.NO_AUTO_START, 10000, this._cancellable, (bus, result) => {
                let props = null;
                try {
                    [props] = bus.call_finish(result).recursiveUnpack();
                } catch (e) {
                    if (this._cancellable.is_cancelled())
                        return;
                    console.debug(`Remote It Up: no Away, ${e.message}`);
                }
                if (this._cancellable.is_cancelled() || round !== this._round)
                    return;
                this._props = props;
                this._show();
            });
    }

    _send(method, args = null) {
        this._bus.call(SERVICE, PATH, IFACE, method, args, null, Gio.DBusCallFlags.NO_AUTO_START, 10000,
            this._cancellable, (bus, result) => {
                try {
                    bus.call_finish(result);
                } catch (e) {
                    console.warn(`Remote It Up: ${e.message}`);
                }
            });
    }
});
