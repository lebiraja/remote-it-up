// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only

import Gio from 'gi://Gio';
import GLib from 'gi://GLib';

const SERVICE = 'org.kde.kdeconnect';
const ROOT = '/modules/kdeconnect';
const DAEMON = 'org.kde.kdeconnect.daemon';
const DEVICE = 'org.kde.kdeconnect.device';
const PROPERTIES = 'org.freedesktop.DBus.Properties';
const PORTAL = 'org.freedesktop.portal.Desktop';
const REQUEST = 'org.freedesktop.portal.Request';
const SHOWN = 3;

export const AWAY = {reachable: false, name: '', links: [], charge: -1, charging: false, mirror: [], onScreen: false, notifications: []};

/** The newest notifications first. Ids only ever count up. */
export function newest(ids, count = SHOWN) {
    return ids.map(Number).filter(Number.isFinite).sort((a, b) => b - a).slice(0, count).map(String);
}

/** "wifi" and "bluetooth", from the service's names for its links */
export function linkKinds(providers) {
    const kinds = [];
    if (providers.some(p => /lan/i.test(p)))
        kinds.push('wifi');
    if (providers.some(p => /bluetooth/i.test(p)))
        kinds.push('bluetooth');
    return kinds;
}

/**
 * The paired phone, as the laptop service knows it. Reads only when the service
 * says that something changed, and never starts the service.
 */
export class Phone {
    constructor(onChanged) {
        this._onChanged = onChanged;
        this._cancellable = new Gio.Cancellable();
        this._bus = Gio.DBus.session;
        this._id = null;
        this._timer = 0;
        this._round = 0;
        this.state = AWAY;

        this._signals = [DAEMON, DEVICE, `${DEVICE}.battery`, `${DEVICE}.notifications`, `${DEVICE}.mirror`, `${DEVICE}.laptopscreen`]
            .map(name => this._bus.signal_subscribe(SERVICE, name, null, null, null,
                Gio.DBusSignalFlags.NONE, () => this._refreshSoon()));
        this._watch = Gio.bus_watch_name_on_connection(this._bus, SERVICE, Gio.BusNameWatcherFlags.NONE,
            () => this._refreshSoon(),
            () => {
                this._round++;
                this._id = null;
                this._set({...AWAY, name: this.state.name});
            });
    }

    destroy() {
        this._cancellable.cancel();
        this._signals.forEach(id => this._bus.signal_unsubscribe(id));
        Gio.bus_unwatch_name(this._watch);
        if (this._timer)
            GLib.source_remove(this._timer);
        this._timer = 0;
        this._onChanged = null;
    }

    // --- actions, each throws if the service refuses -----------------------

    toggleMirror(mode) {
        return this._call(`${this._path}/mirror`, `${DEVICE}.mirror`, 'toggle', new GLib.Variant('(s)', [mode]));
    }

    /** A quarter clockwise. An app that uses the webcam stays connected. */
    turnCamera() {
        return this._call(`${this._path}/mirror`, `${DEVICE}.mirror`, 'turnCamera');
    }

    /** Left to right, or back */
    flipCamera() {
        return this._call(`${this._path}/mirror`, `${DEVICE}.mirror`, 'flipCamera');
    }

    /** To the other camera. Asks what is on: with an old state this would turn the webcam off. */
    async switchCamera() {
        const on = await this._webcam();
        if (on)
            await this.toggleMirror(on === 'back' ? 'front' : 'back');
    }

    async stopWebcam() {
        const on = await this._webcam();
        if (on)
            await this.toggleMirror(on);
    }

    async _webcam() {
        const {active = []} = await this._all(`${this._path}/mirror`, `${DEVICE}.mirror`);
        return active.find(mode => mode !== 'screen');
    }

    /** A window with the live picture. The camera is on while it is open. */
    openCamera() {
        return this._call(`${this._path}/mirror`, `${DEVICE}.mirror`, 'openCamera');
    }

    /** Ends the phone's session on this screen */
    stopScreen() {
        return this._call(`${this._path}/laptopscreen`, `${DEVICE}.laptopscreen`, 'stop');
    }

    ring() {
        return this._call(`${this._path}/findmyphone`, `${DEVICE}.findmyphone`, 'ring');
    }

    sendClipboard() {
        return this._call(`${this._path}/clipboard`, `${DEVICE}.clipboard`, 'sendClipboard');
    }

    dismiss(id) {
        return this._call(`${this._path}/notifications/${id}`, `${DEVICE}.notifications.notification`, 'dismiss');
    }

    /** Asks which files to send. Resolves to how many were sent. */
    async sendFiles() {
        const path = this._path;
        const uris = await this._chooseFiles();
        if (uris.length > 0)
            await this._call(`${path}/share`, `${DEVICE}.share`, 'shareUrls', new GLib.Variant('(as)', [uris]));
        return uris.length;
    }

    // --- reading -----------------------------------------------------------

    get _path() {
        return `${ROOT}/devices/${this._id}`;
    }

    _set(state) {
        this.state = state;
        this._onChanged?.(state);
    }

    /** Signals come in bursts, eg. when the phone connects. One read answers them all. */
    _refreshSoon() {
        if (this._timer)
            return;
        this._timer = GLib.timeout_add(GLib.PRIORITY_LOW, 200, () => {
            this._timer = 0;
            this._refresh().catch(e => {
                if (!this._cancellable.is_cancelled())
                    console.warn(`Remote It Up: ${e.message}`);
            });
            return GLib.SOURCE_REMOVE;
        });
    }

    async _refresh() {
        const round = ++this._round;
        const list = async onlyReachable => (await this._call(ROOT, DAEMON, 'devices',
            new GLib.Variant('(bb)', [onlyReachable, true])))[0];
        const reachable = (await list(true))[0];
        const id = reachable ?? (await list(false))[0];
        if (round !== this._round)
            return;
        this._id = id ?? null;
        if (!id) {
            this._set(AWAY);
            return;
        }

        const path = this._path;
        const device = await this._all(path, DEVICE);
        if (!reachable) {
            if (round === this._round)
                this._set({...AWAY, name: device.name ?? ''});
            return;
        }
        // Any of these can be turned off in the app's settings
        const [battery, mirror, screen, ids] = await Promise.all([
            this._all(`${path}/battery`, `${DEVICE}.battery`).catch(() => ({})),
            this._all(`${path}/mirror`, `${DEVICE}.mirror`).catch(() => ({})),
            this._all(`${path}/laptopscreen`, `${DEVICE}.laptopscreen`).catch(() => ({})),
            this._call(`${path}/notifications`, `${DEVICE}.notifications`, 'activeNotifications').then(r => r[0]).catch(() => []),
        ]);
        const notifications = await Promise.all(newest(ids).map(async n => {
            const all = await this._all(`${path}/notifications/${n}`, `${DEVICE}.notifications.notification`).catch(() => null);
            return all && {
                id: n,
                app: all.appName ?? '',
                title: all.title || all.ticker || '',
                text: all.text ?? '',
                dismissable: all.dismissable ?? false,
            };
        }));
        if (round !== this._round)
            return;
        this._set({
            reachable: true,
            name: device.name ?? '',
            links: linkKinds(device.activeProviderNames ?? []),
            charge: battery.charge ?? -1,
            charging: battery.isCharging ?? false,
            mirror: mirror.active ?? [],
            onScreen: screen.active ?? false,
            notifications: notifications.filter(Boolean),
        });
    }

    async _all(path, name) {
        const [all] = await this._call(path, PROPERTIES, 'GetAll', new GLib.Variant('(s)', [name]));
        return all;
    }

    _call(path, iface, method, args = null, service = SERVICE) {
        return new Promise((resolve, reject) => {
            this._bus.call(service, path, iface, method, args, null, Gio.DBusCallFlags.NO_AUTO_START, 10000,
                this._cancellable, (bus, result) => {
                    try {
                        resolve(bus.call_finish(result).recursiveUnpack());
                    } catch (e) {
                        reject(e);
                    }
                });
        });
    }

    /** The desktop's own file dialog, through the portal */
    _chooseFiles() {
        return new Promise((resolve, reject) => {
            const token = `remoteitup${GLib.random_int()}`;
            const sender = this._bus.get_unique_name().slice(1).replaceAll('.', '_');
            const request = `/org/freedesktop/portal/desktop/request/${sender}/${token}`;
            const signal = this._bus.signal_subscribe(PORTAL, REQUEST, 'Response', request, null,
                Gio.DBusSignalFlags.NONE, (_bus, _sender, _path, _iface, _name, parameters) => {
                    done();
                    const [response, results] = parameters.recursiveUnpack();
                    resolve(response === 0 ? results.uris ?? [] : []);
                });
            this._signals.push(signal); // for destroy(), if the dialog is still open then
            const done = () => {
                this._signals = this._signals.filter(id => id !== signal);
                this._bus.signal_unsubscribe(signal);
            };
            this._bus.call(PORTAL, '/org/freedesktop/portal/desktop', 'org.freedesktop.portal.FileChooser', 'OpenFile',
                new GLib.Variant('(ssa{sv})', ['', 'Send to phone', {
                    handle_token: new GLib.Variant('s', token),
                    accept_label: new GLib.Variant('s', 'Send'),
                    multiple: new GLib.Variant('b', true),
                }]),
                null, Gio.DBusCallFlags.NONE, -1, this._cancellable, (bus, result) => {
                    try {
                        bus.call_finish(result);
                    } catch (e) {
                        if (!this._cancellable.is_cancelled())
                            done();
                        reject(e);
                    }
                });
        });
    }
}
