// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only

import GObject from 'gi://GObject';
import St from 'gi://St';

// The colours and the drawing are those of the clock in Lebi's Ship Console (lib/theme.js, lib/clock.js). Keep them alike.
const hex = h => [1, 3, 5].map(i => parseInt(h.slice(i, i + 2), 16) / 255);
const TEAL = hex('#4D9DA9');
const CYAN = hex('#B5E1EA');
const GOLD = hex('#E3A94F');
const RED = hex('#E5504F');
const SEGMENTS = 40;

/** The phone's battery as a ring of segments that go out one by one. */
export const BatteryRing = GObject.registerClass(
class RiuBatteryRing extends St.DrawingArea {
    constructor() {
        super({style_class: 'riu-ring'});
        this._charge = -1;
    }

    /** @param charge percent, or below 0 when it is not known */
    setCharge(charge) {
        if (charge === this._charge)
            return;
        this._charge = charge;
        this.queue_repaint();
    }

    vfunc_repaint() {
        const cr = this.get_context();
        const {scaleFactor} = St.ThemeContext.get_for_stage(global.stage);
        const [w, h] = this.get_surface_size().map(v => v / scaleFactor);
        const outer = Math.min(w, h) / 2 - 1.5;
        const inner = outer - 15;
        cr.scale(scaleFactor, scaleFactor);
        cr.translate(w / 2, h / 2);

        cr.setLineWidth(1);
        cr.setSourceRGBA(...TEAL, 0.5);
        for (const r of [outer, inner]) {
            cr.newSubPath();
            cr.arc(0, 0, r, 0, 2 * Math.PI);
            cr.stroke();
        }

        const color = this._charge < 10 ? RED : this._charge < 30 ? GOLD : CYAN;
        const lit = Math.ceil(Math.max(0, this._charge) / 100 * SEGMENTS);
        const step = 2 * Math.PI / SEGMENTS;
        cr.setLineWidth(8);
        for (let i = 0; i < SEGMENTS; i++) {
            const from = -Math.PI / 2 + i * step + step * 0.16;
            cr.setSourceRGBA(...(i < lit ? color : TEAL), i < lit ? 0.92 : 0.2);
            cr.arc(0, 0, (outer + inner) / 2, from, from + step * 0.68);
            cr.stroke();
        }

        // The clamps that hold the two rings together
        cr.setLineWidth(2.5);
        cr.setSourceRGBA(...TEAL, 0.9);
        for (let i = 0; i < 3; i++) {
            const a = -Math.PI / 2 + i * 2 * Math.PI / 3;
            for (const r of [inner, outer]) {
                cr.arc(0, 0, r, a - 0.13, a + 0.13);
                cr.stroke();
            }
        }
        cr.$dispose();
    }
});
