// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only

// Where the parts around a mirrored phone go. Numbers only, so that gnome/test.js can check them.

/** How far below the phone's top edge the pointer brings up the bar */
const REACH = 26;

/** The window made smaller, never larger, and moved so that its body and the bar above fit in the area. */
export function fit(window, area, bezel, bar) {
    const scale = Math.min(1,
        (area.width - 4 * bezel) / window.width,
        (area.height - 4 * bezel - bar) / window.height);
    const width = Math.round(window.width * scale);
    const height = Math.round(window.height * scale);
    const between = (value, low, high) => Math.max(low, Math.min(value, high));
    return {
        x: between(Math.round(window.x + (window.width - width) / 2), area.x + 2 * bezel, area.x + area.width - 2 * bezel - width),
        y: between(window.y, area.y + 2 * bezel + bar, area.y + area.height - 2 * bezel - height),
        width, height,
    };
}

/** Top of the bar, measured from the window. Lies over the phone when there is no room above it. */
export function barTop(windowY, areaY, bezel, bar) {
    return Math.max(-bezel - bar, areaY - windowY);
}

/** Whether the pointer, measured from the window, should show the bar. `bar` is its height, 0 while hidden. */
export function revealsBar(x, y, width, top, bezel, bar) {
    const from = bar > 0 ? top : -bezel;
    const to = Math.max(REACH, bar > 0 ? top + bar : 0);
    return x >= -bezel && x <= width + bezel && y >= from && y <= to;
}

/** 'nw', 'ne', 'sw', 'se', or null away from the corners */
export function cornerAt(x, y, width, height, size) {
    const vertical = y < size ? 'n' : y > height - size ? 's' : null;
    const horizontal = x < size ? 'w' : x > width - size ? 'e' : null;
    return vertical && horizontal ? vertical + horizontal : null;
}
