<!-- SPDX-FileCopyrightText: 2027 Lebi -->
<!-- SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL -->
# Away lab

A test place for the two carriers, on this laptop only. Everything listens on 127.0.0.1.

    (cd ../relay && npm ci --ignore-scripts)      once
    ./run.sh                                      prints the two ws:// addresses, Ctrl-C ends it
    ./run.sh --delay 40 --jitter 10 --rate 3000   the same with a bad line
    node --test test.mjs                          proves that the lab works

A carrier connects to the printed address. It gets the same messages as from the real relay.

**Never deploy `relay/`.** It runs the real relay code but asks for no certificate. It has no wrangler configuration on purpose.

## Bad line
The options count for both lines. `--delay` and `--jitter` are ms in each direction, `--rate` is kbit/s.
`--cut-every <s>` breaks the connections again and again. `--stall-at <s>` (after the start) with `--stall-for <s>` stops all bytes while the connection stays open. Without `--stall-for` it lasts until `ok`.

Type while it runs. Add `phone` or `laptop` in front for one line only:

| Command | Effect |
|---|---|
| `stall 50` | Nothing passes for 50 s |
| `stall` | Nothing passes until `ok` |
| `ok` | End the stall |
| `cut` | Break the connections now |
| `delay 200`, `jitter 50`, `rate 500` | Change the line. `rate 0` is no limit |

Commands also work from a script, for example through a pipe to `run.sh`.

## Refusals
Add `&refuse=403` or `&refuse=429` to the address, or send the header `X-Lab-Refuse: 403`.

## Not like the real thing
No TLS and no certificates on the outside (`ws://`, not `wss://`). A new connection during a stall is still accepted.
