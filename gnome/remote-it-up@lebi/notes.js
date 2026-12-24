// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only

import Gio from 'gi://Gio';
import GLib from 'gi://GLib';

const SHOWN = 3;
// A tick can be taken back for this long
const SETTLE_MS = 1500;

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

/** The ids in todos-done.json. The app writes the same file, see NotesTodos. */
export function parseDone(text) {
    try {
        const {done} = JSON.parse(text);
        return Array.isArray(done) ? done.filter(id => typeof id === 'string') : [];
    } catch {
        return [];
    }
}

/** The tasks that are left, of the newest notes first, and how many there are in all. */
export function parseTodos(text, done) {
    let notes;
    try {
        notes = JSON.parse(text)?.notes;
    } catch {
        notes = null;
    }
    const left = (Array.isArray(notes) ? notes : [])
        .filter(n => Number.isFinite(n?.createdAt) && Array.isArray(n.todos))
        .sort((a, b) => b.createdAt - a.createdAt)
        .flatMap(n => n.todos)
        .filter(t => typeof t?.id === 'string' && typeof t.text === 'string' && !done.includes(t.id));
    return {left: left.length, todos: left.slice(0, SHOWN).map(({id, text: words}) => ({id, text: words}))};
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
        this._ticked = new Set();
        this._text = '';
        this._done = [];
        this._parse();
        const dir = Gio.File.new_for_path(GLib.build_filenamev([GLib.get_user_data_dir(), 'remote-it-up']));
        GLib.mkdir_with_parents(dir.get_path(), 0o700);
        this._file = dir.get_child('notes.json');
        this._doneFile = dir.get_child('todos-done.json');
        this._monitor = dir.monitor_directory(Gio.FileMonitorFlags.WATCH_MOVES, null);
        this._monitor.connect('changed', () => this._readSoon());
        this._readSoon();
    }

    destroy() {
        this._cancellable.cancel();
        this._monitor.cancel();
        if (this._timer)
            GLib.source_remove(this._timer);
        this._timer = 0;
        if (this._tickTimer)
            this._saveTicks();
        this._onChanged = null;
    }

    /** Ticks a task, or takes that back. It is saved a moment later. */
    tick(id) {
        if (!this._ticked.delete(id))
            this._ticked.add(id);
        if (this._tickTimer)
            GLib.source_remove(this._tickTimer);
        this._tickTimer = GLib.timeout_add(GLib.PRIORITY_DEFAULT, SETTLE_MS, () => {
            this._saveTicks();
            this._parse();
            this._onChanged?.(this.state);
            return GLib.SOURCE_REMOVE;
        });
        return this._ticked.has(id);
    }

    _saveTicks() {
        this._tickTimer = 0;
        const ticked = [...this._ticked];
        this._ticked.clear();
        if (ticked.length === 0)
            return;
        try {
            // Read again: the app may have changed it. A tiny file, and nothing may come in between.
            const path = this._doneFile.get_path();
            const text = GLib.file_test(path, GLib.FileTest.EXISTS) ? new TextDecoder().decode(GLib.file_get_contents(path)[1]) : '';
            const done = [...new Set([...parseDone(text), ...ticked])].sort();
            GLib.file_set_contents_full(path, JSON.stringify({done}), GLib.FileSetContentsFlags.CONSISTENT, 0o600);
            this._done = done;
        } catch (e) {
            console.warn(`Remote It Up: cannot save the ticks, ${e.message}`);
        }
    }

    _parse() {
        this.state = {...parseNotes(this._text), ...parseTodos(this._text, this._done), ticked: this._ticked};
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
            Promise.all([this._read(this._file), this._read(this._doneFile)]).then(([notes, done]) => {
                if (this._cancellable.is_cancelled())
                    return;
                this._text = notes;
                this._done = parseDone(done);
                this._parse();
                this._onChanged?.(this.state);
            }).catch(e => console.warn(`Remote It Up: ${e.message}`));
            return GLib.SOURCE_REMOVE;
        });
    }

    /** The file's text, or nothing if there is none */
    _read(file) {
        return new Promise(resolve => file.load_contents_async(this._cancellable, (_, result) => {
            try {
                resolve(new TextDecoder().decode(file.load_contents_finish(result)[1]));
            } catch (e) {
                if (!e.matches?.(Gio.IOErrorEnum, Gio.IOErrorEnum.NOT_FOUND) && !this._cancellable.is_cancelled())
                    console.warn(`Remote It Up: cannot read the notes, ${e.message}`);
                resolve('');
            }
        }));
    }
}
