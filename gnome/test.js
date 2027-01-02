// Run: gjs -m gnome/test.js
// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only
import GLib from 'gi://GLib';
import System from 'system';

import {awaySwitch, awayView, since} from './remote-it-up@lebi/awayview.js';
import {cropBehind} from './remote-it-up@lebi/backdrop.js';
import {barTop, cornerAt, fit, revealsBar} from './remote-it-up@lebi/frame.js';
import {length, parseDone, parseNotes, parseTodos, when} from './remote-it-up@lebi/notes.js';
import {linkKinds, newest} from './remote-it-up@lebi/phone.js';

let failed = 0;
function same(name, got, wanted) {
    const ok = JSON.stringify(got) === JSON.stringify(wanted);
    failed += ok ? 0 : 1;
    print(`${ok ? 'PASS' : 'FAIL'} ${name}${ok ? '' : `: ${JSON.stringify(got)}, wanted ${JSON.stringify(wanted)}`}`);
}

same('newest counts, it does not sort as text', newest(['9', '10', '2', '11']), ['11', '10', '9']);
same('newest with none', newest([]), []);
same('both links', linkKinds(['BluetoothLinkProvider', 'LanLinkProvider']), ['wifi', 'bluetooth']);
same('bluetooth alone', linkKinds(['BluetoothLinkProvider']), ['bluetooth']);
same('crop, same shape', cropBehind({width: 960, height: 600}, {width: 1920, height: 1200}, {x: 480, y: 300, width: 960, height: 600}),
    {x: 0.25, y: 0.25, width: 0.5, height: 0.5});
same('crop, wide picture loses its sides', cropBehind({width: 4000, height: 1000}, {width: 2000, height: 1000}, {x: 0, y: 0, width: 1000, height: 500}),
    {x: 0.25, y: 0, width: 0.25, height: 0.5});
const area = {x: 0, y: 32, width: 1920, height: 1168};
same('tall phone is made to fit', fit({x: 700, y: 60, width: 497, height: 1110}, area, 9, 52), {x: 707, y: 102, width: 484, height: 1080});
same('small phone keeps its size', fit({x: 700, y: 300, width: 300, height: 670}, area, 9, 52), {x: 700, y: 300, width: 300, height: 670});
same('wide phone at the edge', fit({x: 1500, y: 40, width: 670, height: 300}, area, 9, 52), {x: 1232, y: 102, width: 670, height: 300});
same('bar above, and over the phone at the top', [barTop(400, 32, 9, 52), barTop(40, 32, 9, 52)], [-61, -8]);
same('bar comes near the top only', [revealsBar(100, 10, 484, -61, 9, 0), revealsBar(100, 200, 484, -61, 9, 0), revealsBar(100, -40, 484, -61, 9, 0)], [true, false, false]);
same('bar stays while pointed at', [revealsBar(100, -40, 484, -61, 9, 44), revealsBar(100, -14, 484, -61, 9, 44), revealsBar(600, -40, 484, -61, 9, 44)], [true, true, false]);
same('corners', [cornerAt(0, 0, 484, 1080, 50), cornerAt(480, 1085, 484, 1080, 50), cornerAt(240, -5, 484, 1080, 50)], ['nw', 'se', null]);
const note = (id, at, extra = {}) => ({key: `${id}-${at}`, title: `N${id}`, createdAt: at, durationMs: 60000, status: 'done', ...extra});
same('three newest notes', parseNotes(JSON.stringify({notes: [note(1, 10), note(2, 40), note(3, 20), note(4, 30)]})).notes.map(n => n.key), ['2-40', '4-30', '3-20']);
same('a key that is not one is left out', parseNotes(JSON.stringify({notes: [note(1, 10, {key: '1-1; reboot'}), note(1, 10, {key: '--x'}), null]})).notes, []);
same('broken index', parseNotes('{"notes": 7'), {state: 'idle', waiting: 0, notes: []});
same('index of another shape', parseNotes('[1]'), {state: 'idle', waiting: 0, notes: []});
const todos = JSON.stringify({notes: [note(1, 10, {todos: [{id: 'a', text: 'A'}, {id: 'b', text: 'B'}]}), note(2, 40, {todos: [{id: 'c', text: 'C'}, {id: 'd', text: 'D'}, {id: 7}]}), note(3, 50)]});
same('tasks of the newest note first', parseTodos(todos, ['d']), {left: 3, todos: [{id: 'c', text: 'C'}, {id: 'a', text: 'A'}, {id: 'b', text: 'B'}]});
same('only three tasks are shown', [parseTodos(todos, []).left, parseTodos(todos, []).todos.length], [4, 3]);
same('no tasks in a broken index', [parseTodos('{', []), parseTodos('null', [])], [{left: 0, todos: []}, {left: 0, todos: []}]);
same('done ids', [parseDone('{"done": ["a", 3]}'), parseDone(''), parseDone('null'), parseDone('{"done": 7}')], [['a'], [], [], []]);
const now = GLib.DateTime.new_local(2026, 1, 1, 0, 30, 0);
const at = (...d) => GLib.DateTime.new_local(...d, 0).to_unix() * 1000;
same('today, just after midnight', when(at(2026, 1, 1, 0, 5), {now}), '00:05');
same('twelve hours', when(at(2026, 1, 1, 0, 5), {now, twelve: true}), '12:05 AM');
same('yesterday was last year', when(at(2025, 12, 31, 23, 50), {now}), 'Yesterday');
same('another year', when(at(2025, 12, 12, 9, 0), {now}), '12 Dec 2025');
same('lengths', [20000, 240000, 3780000].map(length), ['under 1 min', '4 min', '1 h 3 min']);
const away = {configured: true, enabled: true, state: 'waiting', deviceName: 'Pixel', open: false, since: at(2026, 1, 1, 0, 5)};
const view = more => awayView({...away, ...more}, {now});
same('away is not shown', [awayView(null), view({configured: false}), view({enabled: false}), view({state: 'off'}), awayView({})], [null, null, null, null, null]);
same('no switch before the setup', [awaySwitch(null), awaySwitch({}), awaySwitch({...away, configured: false})], [null, null, null]);
same('switch', [{enabled: false, state: 'off'}, {}, {state: 'connected'}, {state: 'offline'}, {state: 'new'}].map(more => awaySwitch({...away, ...more})),
    [{on: false, text: 'Off'}, {on: true, text: 'Ready for your phone'}, {on: true, text: 'Phone connected'}, {on: true, text: 'This laptop cannot reach the relay'}, {on: true, text: 'On'}]);
same('away waiting', view({}), {level: 'alone', icon: 'network-server-symbolic', title: 'Away is on', detail: ['No phone is connected', 'since 00:05'],
    what: 'A private connection between the owner\'s own two devices', items: ['off']});
const linked = view({state: 'connected'});
const opened = view({state: 'connected', open: true});
same('away connected', [linked.level, linked.title, linked.detail, linked.items], ['connected', 'Pixel is connected from far away', ['since 00:05'], ['hangUp', 'off']]);
same('away open', [opened.level, opened.detail], ['open', ['It can see and change things on this laptop', 'since 00:05']]);
same('away icons differ', new Set([view({}).icon, linked.icon, opened.icon]).size, 3);
same('away, open without a phone is not open', [view({open: true}).level, view({open: true}).items], ['alone', ['off']]);
same('away without a name', view({state: 'connected', deviceName: ''}).title, 'The phone is connected from far away');
same('away, every state has words', ['connecting', 'offline', 'refused', 'limit', 'not-set-up'].map(state => view({state}).detail[0]),
    ['Connecting', 'This laptop cannot reach the relay', 'The relay refused this laptop', 'The relay takes no more calls for now', 'The setup is not complete']);
same('away, a state from later', [view({state: 'new', since: 0}).title, view({state: 'new', since: 0}).detail], ['Away is on', []]);
same('since another day, and twelve hours', [since(at(2025, 12, 31, 23, 50), {now}), since(at(2026, 1, 1, 14, 5), {now, twelve: true}), since(0)],
    ['since 31 Dec, 23:50', 'since 2:05 PM', '']);
System.exit(failed ? 1 : 0);
