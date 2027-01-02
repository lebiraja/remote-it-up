// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only

import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import Meta from 'gi://Meta';
import St from 'gi://St';

import {Extension} from 'resource:///org/gnome/shell/extensions/extension.js';
import * as Main from 'resource:///org/gnome/shell/ui/main.js';

import {AwayMenu} from './away.js';
import {blurredWallpaper, forgetOthers} from './backdrop.js';
import {Mirrors} from './mirror.js';
import {Notes} from './notes.js';
import {NotesPanel, PhonePanel} from './panel.js';
import {Phone} from './phone.js';
import {WebcamMenu} from './webcam.js';

// Gaps to the main screen's edges, left and top the same as Lebi's widgets on the right
const LEFT = 30;
const TOP = 60;
const BOTTOM = 30;
const GAP = 16;

export default class RemoteItUpExtension extends Extension {
    enable() {
        this._mirrors = new Mirrors();
        this._cancellable = new Gio.Cancellable();
        this._phone = new Phone(state => {
            this._panel?.update(state);
            this._webcam?.update(state);
        });
        this._panel = new PhonePanel(this._phone, on => this._away?.setEnabled(on));
        this._webcam = new WebcamMenu(this._phone);
        Main.panel.addToStatusArea(this.uuid, this._webcam);
        this._away = new AwayMenu(view => this._panel?.updateAway(view));
        Main.panel.addToStatusArea(`${this.uuid}-away`, this._away);
        this._notes = new Notes(state => this._notesPanel?.update(state));
        this._notesPanel = new NotesPanel(this._notes);
        this._panels = {backdrop: this._panel, notes: this._notesPanel};
        Object.values(this._panels).forEach(panel => global.window_group.add_child(panel));

        this._background = new Gio.Settings({schema_id: 'org.gnome.desktop.background'});
        this._interface = new Gio.Settings({schema_id: 'org.gnome.desktop.interface'});
        this._background.connectObject('changed', () => this._watchWallpaper(), this);
        this._interface.connectObject('changed::color-scheme', () => this._watchWallpaper(), this);
        global.display.connectObject('restacked', () => this._stack(), this);
        Main.layoutManager.connectObject('monitors-changed', () => this._place(), this);
        St.ThemeContext.get_for_stage(global.stage).connectObject('notify::scale-factor', () => this._place(), this);
        Object.values(this._panels).forEach(panel => panel.connectObject('notify::height', () => this._placeSoon(), this));

        this._place();
        this._stack();
        this._watchWallpaper();
    }

    disable() {
        this._mirrors.destroy();
        this._mirrors = null;
        this._cancellable.cancel();
        if (this._drawTimer)
            GLib.source_remove(this._drawTimer);
        this._drawTimer = 0;
        if (this._placeLater)
            global.compositor.get_laters().remove(this._placeLater);
        this._placeLater = 0;
        this._monitor?.cancel();
        this._background.disconnectObject(this);
        this._interface.disconnectObject(this);
        global.display.disconnectObject(this);
        Main.layoutManager.disconnectObject(this);
        St.ThemeContext.get_for_stage(global.stage).disconnectObject(this);
        this._webcam.destroy();
        this._away.destroy();
        this._away = null;
        this._phone.destroy();
        this._notes.destroy();
        for (const panel of Object.values(this._panels)) {
            panel.disconnectObject(this);
            panel.destroy();
        }
        this._webcam = this._panels = this._notesPanel = this._notes = this._panel = this._phone = this._background = this._interface = this._monitor = this._cancellable = null;
    }

    /** Not while the panels are being laid out, which is when their height changes */
    _placeSoon() {
        this._placeLater ||= global.compositor.get_laters().add(Meta.LaterType.BEFORE_REDRAW, () => {
            this._placeLater = 0;
            this._place();
            return GLib.SOURCE_REMOVE;
        });
    }

    _place() {
        const monitor = Main.layoutManager.primaryMonitor;
        this._panel.visible = Boolean(monitor);
        this._notesPanel.visible = Boolean(monitor);
        if (!monitor)
            return;
        this._panel.set_position(monitor.x + LEFT, monitor.y + TOP);
        // On a small screen the phone comes first
        const height = this._notesPanel.fit(monitor.height - BOTTOM - TOP - this._panel.height - GAP);
        this._notesPanel.visible = height > 0;
        this._notesPanel.set_position(monitor.x + LEFT, monitor.y + monitor.height - BOTTOM - height);
        this._drawSoon();
    }

    /** Above the wallpaper and the desktop icons' window, below every other window. */
    _stack() {
        const group = global.window_group;
        const below = global.get_window_actors()
            .filter(actor => actor.get_parent() === group && actor.meta_window?.get_window_type() === Meta.WindowType.DESKTOP)
            .pop() ?? Main.layoutManager._backgroundGroup;
        let last = below;
        for (const panel of Object.values(this._panels)) {
            if (panel.get_previous_sibling() !== last)
                group.set_child_above_sibling(panel, last);
            last = panel;
        }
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
            for (const [name, panel] of Object.entries(this._panels)) {
                this._drawBackdrop(name, panel).catch(e => {
                    if (!e.matches?.(Gio.IOErrorEnum, Gio.IOErrorEnum.CANCELLED))
                        console.warn(`Remote It Up: no blurred wallpaper, ${e.message}`);
                });
            }
            return GLib.SOURCE_REMOVE;
        });
    }

    async _drawBackdrop(name, panel) {
        const monitor = Main.layoutManager.primaryMonitor;
        const [width, height] = panel.get_size();
        const zoomed = this._background.get_string('picture-options') === 'zoom';
        if (!monitor || !this._wallpaper || !zoomed || width < 1 || height < 1) {
            panel.setBackdrop(null);
            return;
        }
        const cancellable = this._cancellable;
        const box = {x: panel.x - monitor.x, y: panel.y - monitor.y, width, height};
        const file = await blurredWallpaper(this._wallpaper, monitor, box, cancellable, name);
        if (cancellable.is_cancelled()) {
            file.delete_async(GLib.PRIORITY_LOW, null, null);
            return;
        }
        panel.setBackdrop(file.get_uri());
        forgetOthers(file);
    }
}
