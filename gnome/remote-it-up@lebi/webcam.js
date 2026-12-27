// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only

import GObject from 'gi://GObject';
import St from 'gi://St';

import * as PanelMenu from 'resource:///org/gnome/shell/ui/panelMenu.js';

/** In the top bar while the phone is a webcam, because a call covers the panel on the desktop. */
export const WebcamMenu = GObject.registerClass(
class RiuWebcamMenu extends PanelMenu.Button {
    constructor(phone) {
        super(0.5, 'Phone webcam');
        this.add_child(new St.Icon({icon_name: 'camera-web-symbolic', style_class: 'system-status-icon'}));
        this._add('Turn the picture', 'object-rotate-right-symbolic', () => phone.turnCamera());
        this._add('Mirror the picture', 'object-flip-horizontal-symbolic', () => phone.flipCamera());
        this._add('Switch camera', 'camera-switch-symbolic', () => phone.switchCamera());
        this._add('Turn the webcam off', 'window-close-symbolic', () => phone.stopWebcam());
        this.update(phone.state);
    }

    update({mirror}) {
        this.visible = mirror.some(mode => mode !== 'screen');
    }

    _add(title, icon, action) {
        this.menu.addAction(title, () => action().catch(e => console.warn(`Remote It Up: ${e.message}`)), icon);
    }
});
