// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only

import Cairo from 'cairo';
import GObject from 'gi://GObject';
import St from 'gi://St';

// The colours and the drawing are those of Lebi's Ship Console (lib/theme.js, lib/fuel.js). Keep them alike.
const hex = h => [1, 3, 5].map(i => parseInt(h.slice(i, i + 2), 16) / 255);
const TINT = hex('#061315');
const TEAL = hex('#4D9DA9');
const CYAN = hex('#B5E1EA');
const GREEN = hex('#3F9C7D');
const GOLD = hex('#E3A94F');
const RED = hex('#E5504F');
const VALVE = 14;

function roundedRect(cr, x, y, w, h, r) {
    cr.newSubPath();
    cr.arc(x + w - r, y + r, r, -Math.PI / 2, 0);
    cr.arc(x + w - r, y + h - r, r, 0, Math.PI / 2);
    cr.arc(x + r, y + h - r, r, Math.PI / 2, Math.PI);
    cr.arc(x + r, y + r, r, Math.PI, Math.PI * 1.5);
    cr.closePath();
}

/** The phone's battery as an air tank. */
export const Tank = GObject.registerClass(
class RiuTank extends St.DrawingArea {
    constructor() {
        super({style_class: 'riu-tank'});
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
        const [w, full] = this.get_surface_size().map(v => v / scaleFactor);
        const [y, h] = [VALVE, full - VALVE];
        cr.scale(scaleFactor, scaleFactor);

        cr.setSourceRGBA(...TEAL, 0.75);
        cr.rectangle(w / 2 - 5, y - 9, 10, 9);
        cr.fill();
        roundedRect(cr, w / 2 - 11, 0, 22, 5, 2);
        cr.fill();

        roundedRect(cr, 0, y, w, h, w / 2);
        cr.setSourceRGBA(...TINT, 0.55);
        cr.fillPreserve();
        cr.save();
        cr.clip();
        if (this._charge > 0) {
            const color = this._charge < 10 ? RED : this._charge < 30 ? GOLD : GREEN;
            const level = h * Math.min(100, this._charge) / 100;
            const body = new Cairo.LinearGradient(0, 0, w, 0);
            body.addColorStopRGBA(0, ...color.map(v => v * 0.55), 0.95);
            body.addColorStopRGBA(0.3, ...color, 0.95);
            body.addColorStopRGBA(1, ...color.map(v => v * 0.35), 0.95);
            cr.setSource(body);
            cr.rectangle(0, y + h - level, w, level);
            cr.fill();
            cr.setSourceRGBA(...CYAN, 0.8);
            cr.rectangle(0, y + h - level, w, 1.5);
            cr.fill();
        }
        cr.setSourceRGBA(...CYAN, 0.45);
        for (const q of [0.25, 0.5, 0.75]) {
            cr.rectangle(w - 11, Math.round(y + h * q), 11, 1);
            cr.fill();
        }
        cr.restore();

        roundedRect(cr, 0.5, y + 0.5, w - 1, h - 1, (w - 1) / 2);
        cr.setLineWidth(1);
        cr.setSourceRGBA(...TEAL, 0.8);
        cr.stroke();
        cr.$dispose();
    }
});
