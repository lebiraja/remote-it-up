// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only

import Gio from 'gi://Gio';
import GLib from 'gi://GLib';

const SHOWN = 3;

/** What the widget shows, from the index that the laptop service writes. See NotesStore in plugins/notes. */
export function parseNotes(text) {
    let index;
    try {
        index = JSON.parse(text);
    } catch {
        return {state: 'idle', waiting: 0, notes: []};
    }
    const notes = Array.isArray(index?.notes) ? index.notes : [];
    return {
        state: typeof index?.state === 'string' ? index.state : 'idle',
        waiting: Number(index?.waiting) || 0,
        notes: notes
            // The key goes into a command line
            .filter(n => /^\d{1,18}-\d{1,18}$/.test(n?.key) && Number.isFinite(n.createdAt))
            .sort((a, b) => b.createdAt - a.createdAt)
            .slice(0, SHOWN)
            .map(n => ({key: n.key, title: String(n.title ?? ''), createdAt: n.createdAt,
                durationMs: Number(n.durationMs) || 0, working: n.status === 'working'})),
    };
}

/** "10:13", "Yesterday" or "12 Dec" */
export function when(ms, {now = GLib.DateTime.new_now_local(), twelve = false} = {}) {
    const then = GLib.DateTime.new_from_unix_local(Math.floor(ms / 1000));
    const date = d => d.format('%F');
    if (date(then) === date(now))
        return then.format(twelve ? '%-l:%M %p' : '%H:%M').trim();
    if (date(then) === date(now.add_days(-1)))
        return 'Yesterday';
    return then.format(then.get_year() === now.get_year() ? '%-d %b' : '%-d %b %Y');
}

export function length(ms) {
    const minutes = Math.round(ms / 60000);
    return minutes < 1 ? 'under 1 min' : minutes < 60 ? `${minutes} min` : `${Math.floor(minutes / 60)} h ${minutes % 60} min`;
}

/** Reads the index when it changes. */
export class Notes {
    constructor(onChanged) {
        this._onChanged = onChanged;
        this._cancellable = new Gio.Cancellable();
        this._interface = new Gio.Settings({schema_id: 'org.gnome.desktop.interface'});
        this.state = parseNotes('');
        const dir = Gio.File.new_for_path(GLib.build_filenamev([GLib.get_user_data_dir(), 'remote-it-up']));
        GLib.mkdir_with_parents(dir.get_path(), 0o700);
        this._file = dir.get_child('notes.json');
        this._monitor = this._file.monitor_file(Gio.FileMonitorFlags.WATCH_MOVES, null);
        this._monitor.connect('changed', () => this._readSoon());
        this._readSoon();
    }

    destroy() {
        this._cancellable.cancel();
        this._monitor.cancel();
        if (this._timer)
            GLib.source_remove(this._timer);
        this._timer = 0;
        this._onChanged = null;
    }

    /** The clock in the top bar counts to twelve */
    get twelve() {
        return this._interface.get_string('clock-format') === '12h';
    }

    /** Opens the app at a note, or at the list. */
    open(key = 'all') {
        Gio.AppInfo.create_from_commandline(`kdeconnect-app --notes ${key}`, 'Remote It Up', Gio.AppInfoCreateFlags.NONE)
            .launch([], global.create_app_launch_context(0, -1));
    }

    _readSoon() {
        this._timer ||= GLib.timeout_add(GLib.PRIORITY_LOW, 300, () => {
            this._timer = 0;
            this._file.load_contents_async(this._cancellable, (file, result) => {
                let text = '';
                try {
                    text = new TextDecoder().decode(file.load_contents_finish(result)[1]);
                } catch (e) {
                    if (this._cancellable.is_cancelled())
                        return;
                    if (!e.matches(Gio.IOErrorEnum, Gio.IOErrorEnum.NOT_FOUND))
                        console.warn(`Remote It Up: cannot read the notes, ${e.message}`);
                }
                this.state = parseNotes(text);
                this._onChanged?.(this.state);
            });
            return GLib.SOURCE_REMOVE;
        });
    }
}
