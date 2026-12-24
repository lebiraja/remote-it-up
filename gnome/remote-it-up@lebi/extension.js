// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only

import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Meta from 'gi://Meta';
import St from 'gi://St';

import {Extension} from 'resource:///org/gnome/shell/extensions/extension.js';
import * as Main from 'resource:///org/gnome/shell/ui/main.js';

import {blurredWallpaper, forgetOthers} from './backdrop.js';
import {PhonePanel} from './panel.js';
import {Phone} from './phone.js';

// Where the panel's top left corner goes, in fractions of the main screen
const LEFT = 0.21;
const TOP = 0.13;

export default class RemoteItUpExtension extends Extension {
    enable() {
        this._cancellable = new Gio.Cancellable();
        this._phone = new Phone(state => this._panel?.update(state));
        this._panel = new PhonePanel(this._phone);
        global.window_group.add_child(this._panel);

        this._background = new Gio.Settings({schema_id: 'org.gnome.desktop.background'});
        this._interface = new Gio.Settings({schema_id: 'org.gnome.desktop.interface'});
        this._background.connectObject('changed', () => this._watchWallpaper(), this);
        this._interface.connectObject('changed::color-scheme', () => this._watchWallpaper(), this);
        global.display.connectObject('restacked', () => this._stack(), this);
        Main.layoutManager.connectObject('monitors-changed', () => this._place(), this);
        St.ThemeContext.get_for_stage(global.stage).connectObject('notify::scale-factor', () => this._place(), this);
        this._panel.connectObject('notify::height', () => this._drawSoon(), this);

        this._place();
        this._stack();
        this._watchWallpaper();
    }

    disable() {
        this._cancellable.cancel();
        if (this._drawTimer)
            GLib.source_remove(this._drawTimer);
        this._drawTimer = 0;
        this._monitor?.cancel();
        this._background.disconnectObject(this);
        this._interface.disconnectObject(this);
        global.display.disconnectObject(this);
        Main.layoutManager.disconnectObject(this);
        St.ThemeContext.get_for_stage(global.stage).disconnectObject(this);
        this._phone.destroy();
        this._panel.disconnectObject(this);
        this._panel.destroy();
        this._panel = this._phone = this._background = this._interface = this._monitor = this._cancellable = null;
    }

    _place() {
        const monitor = Main.layoutManager.primaryMonitor;
        this._panel.visible = Boolean(monitor);
        if (!monitor)
            return;
        this._panel.set_position(monitor.x + Math.round(monitor.width * LEFT), monitor.y + Math.round(monitor.height * TOP));
        this._drawSoon();
    }

    /** Above the wallpaper and the desktop icons' window, below every other window. */
    _stack() {
        const group = global.window_group;
        const below = global.get_window_actors()
            .filter(actor => actor.get_parent() === group && actor.meta_window?.get_window_type() === Meta.WindowType.DESKTOP)
            .pop() ?? Main.layoutManager._backgroundGroup;
        if (this._panel.get_previous_sibling() !== below)
            group.set_child_above_sibling(this._panel, below);
    }

    _watchWallpaper() {
        const dark = this._interface.get_string('color-scheme') === 'prefer-dark';
        const uri = this._background.get_string(dark ? 'picture-uri-dark' : 'picture-uri');
        this._wallpaper = uri ? Gio.File.new_for_uri(uri) : null;
        this._monitor?.cancel();
        // Some apps replace the file and keep its name
        this._monitor = this._wallpaper?.monitor_file(Gio.FileMonitorFlags.NONE, null) ?? null;
        this._monitor?.connect('changed', () => this._drawSoon());
        this._drawSoon();
    }

    _drawSoon() {
        if (this._drawTimer)
            GLib.source_remove(this._drawTimer);
        this._drawTimer = GLib.timeout_add(GLib.PRIORITY_LOW, 300, () => {
            this._drawTimer = 0;
            this._drawBackdrop().catch(e => {
                if (!e.matches?.(Gio.IOErrorEnum, Gio.IOErrorEnum.CANCELLED))
                    console.warn(`Remote It Up: no blurred wallpaper, ${e.message}`);
            });
            return GLib.SOURCE_REMOVE;
        });
    }

    async _drawBackdrop() {
        const monitor = Main.layoutManager.primaryMonitor;
        const [width, height] = this._panel.get_size();
        const zoomed = this._background.get_string('picture-options') === 'zoom';
        if (!monitor || !this._wallpaper || !zoomed || width < 1 || height < 1) {
            this._panel.set_style(null);
            return;
        }
        const cancellable = this._cancellable;
        const box = {x: this._panel.x - monitor.x, y: this._panel.y - monitor.y, width, height};
        const file = await blurredWallpaper(this._wallpaper, monitor, box, cancellable);
        if (cancellable.is_cancelled()) {
            file.delete_async(GLib.PRIORITY_LOW, null, null);
            return;
        }
        this._panel.set_style(`background-image: url("${file.get_uri()}");`);
        forgetOthers(file);
    }
}
