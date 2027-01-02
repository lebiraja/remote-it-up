// SPDX-FileCopyrightText: 2027 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only

// What the top bar says about Away. No Shell imports, so that gnome/test.js can run it.
import GLib from 'gi://GLib';

const WHAT = 'A private connection between the owner\'s own two devices';

// The states of the carrier (docs/away/protocol.md, section 2) while no phone is connected
const ALONE = {
    'connecting': ['network-vpn-acquiring-symbolic', 'Away is on', 'Connecting'],
    'waiting': ['network-server-symbolic', 'Away is on', 'No phone is connected'],
    'offline': ['network-offline-symbolic', 'Away is on', 'This laptop cannot reach the relay'],
    'refused': ['dialog-warning-symbolic', 'Away is on', 'The relay refused this laptop'],
    'limit': ['dialog-warning-symbolic', 'Away is on', 'The relay takes no more calls for now'],
    'not-set-up': ['dialog-warning-symbolic', 'Away is on', 'The setup is not complete'],
};

/** The switch on the panel. Null while Away is not set up, so that nobody sees a button that does nothing. */
export function awaySwitch(props) {
    if (!props?.configured)
        return null;
    if (!props.enabled)
        return {on: false, text: 'Off'};
    if (props.state === 'connected')
        return {on: true, text: 'Phone connected'};
    return {on: true, text: props.state === 'waiting' ? 'Ready for your phone' : ALONE[props.state]?.[2] ?? 'On'};
}

/** "since 14:05", with the day if it is not today. Empty if the time is not known. */
export function since(ms, {now = GLib.DateTime.new_now_local(), twelve = false} = {}) {
    const then = ms > 0 ? GLib.DateTime.new_from_unix_local(Math.floor(ms / 1000)) : null;
    if (!then)
        return '';
    const time = then.format(twelve ? '%-I:%M %p' : '%H:%M');
    const today = then.format('%F') === now.format('%F');
    return today ? `since ${time}` : `since ${then.format('%-e %b')}, ${time}`;
}

/**
 * The service's properties to what is shown. Null means: show nothing at all.
 * `items` are the menu's actions: 'hangUp' and 'off'.
 */
export function awayView(props, options = {}) {
    if (!props?.configured || !props.enabled || props.state === 'off')
        return null;
    const when = since(Number(props.since ?? 0), options);
    if (props.state === 'connected') {
        const open = Boolean(props.open);
        return {
            level: open ? 'open' : 'connected',
            icon: open ? 'view-reveal-symbolic' : 'network-transmit-receive-symbolic',
            title: `${props.deviceName || 'The phone'} is connected from far away`,
            detail: [open ? 'It can see and change things on this laptop' : '', when].filter(Boolean),
            what: WHAT,
            items: ['hangUp', 'off'],
        };
    }
    const [icon, title, detail] = ALONE[props.state] ?? ['network-server-symbolic', 'Away is on', ''];
    return {level: 'alone', icon, title, detail: [detail, when].filter(Boolean), what: WHAT, items: ['off']};
}
