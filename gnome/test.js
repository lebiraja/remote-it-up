// Run: gjs -m gnome/test.js
// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only
import System from 'system';

import {cropBehind} from './remote-it-up@lebi/backdrop.js';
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
System.exit(failed ? 1 : 0);
