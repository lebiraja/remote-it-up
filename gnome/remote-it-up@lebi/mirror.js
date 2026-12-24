// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only

import Clutter from 'gi://Clutter';
import Cogl from 'gi://Cogl';
import GLib from 'gi://GLib';
import GObject from 'gi://GObject';
import Graphene from 'gi://Graphene';
import Meta from 'gi://Meta';
import Pango from 'gi://Pango';
import St from 'gi://St';

import {barTop, cornerAt, fit, revealsBar} from './frame.js';

/** Set by mirror/mirrored */
const APP_ID = 'org.kde.remoteitup.mirror';
/** Tells mirrored that it can leave the title bar out. Gone after logging out. */
const MARK = GLib.build_filenamev([GLib.get_user_runtime_dir(), 'remote-it-up-frame']);

/** Corner radius for each pixel of the short side, from the screen of a Nothing Phone (2) */
const ROUND = 115 / 1080;
const BEZEL = 9;
const BAR = 44;
const GAP = 8;
const HIDE_AFTER = 500;

// Linux key codes. scrcpy listens for Alt and a letter.
const ALT = 56;
const KEYS = {home: 35, recents: 31, back: 48};

const RESIZE = {nw: Meta.GrabOp.RESIZING_NW, ne: Meta.GrabOp.RESIZING_NE, sw: Meta.GrabOp.RESIZING_SW, se: Meta.GrabOp.RESIZING_SE};

const RoundCorners = GObject.registerClass(
class RiuRoundCorners extends Clutter.ShaderEffect {
    vfunc_get_static_snippet() {
        return Cogl.Snippet.new(Cogl.SnippetHook.FRAGMENT, `
            uniform vec2 size;
            uniform float radius;`, `
            vec2 q = abs(cogl_tex_coord_in[0].xy * size - size * 0.5) - size * 0.5 + radius;
            float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
            cogl_color_out *= clamp(0.5 - d, 0.0, 1.0);`);
    }

    resize(width, height, radius) {
        this.set_uniform_float('size', 2, [width, height]);
        this.set_uniform_float('radius', 1, [radius]);
        this.queue_repaint();
    }
});

/** A phone's body around one mirror window, and a bar above it that shows while the pointer is near. */
class Frame {
    constructor(window, actor) {
        this._window = window;
        this._actor = actor;
        this._effect = new RoundCorners();
        // Now and not at the first press, which would be lost while the keyboard is being added
        this._keyboard = global.stage.context.get_backend().get_default_seat().create_virtual_device(Clutter.InputDeviceType.KEYBOARD_DEVICE);

        this._body = new St.Widget({style_class: 'riu-phone-body', reactive: true});
        this._body.connect('button-press-event', (_, event) => this._grab(event, RESIZE[this._corner(event)]));
        this._body.connect('motion-event', (_, event) => this._pointAtCorner(event));

        this._bar = new St.BoxLayout({style_class: 'riu-phone-bar', reactive: true, opacity: 0, visible: false, height: BAR});
        this._bar.add_child(this._button('window-close-symbolic', 'Close', () => window.delete(global.get_current_time())));
        this._bar.add_child(this._button('window-minimize-symbolic', 'Minimize', () => window.minimize()));
        this._title = new St.Label({style_class: 'riu-phone-title', x_align: Clutter.ActorAlign.CENTER, y_align: Clutter.ActorAlign.CENTER});
        this._title.clutter_text.ellipsize = Pango.EllipsizeMode.END;
        // Only this part moves the window: a drag that starts on a button would swallow the click
        const handle = new St.Bin({child: this._title, reactive: true, x_expand: true});
        handle.connect('button-press-event', (_, event) => this._grab(event));
        this._bar.add_child(handle);
        this._bar.add_child(this._button('go-previous-symbolic', 'Back', () => this._press(KEYS.back)));
        this._bar.add_child(this._button('go-home-symbolic', 'Home', () => this._press(KEYS.home)));
        this._bar.add_child(this._button('view-app-grid-symbolic', 'Recent apps', () => this._press(KEYS.recents)));

        actor.insert_child_at_index(this._body, 0);
        actor.add_child(this._bar);
        actor.connectObject('notify::size', () => this._layoutSoon(), 'destroy', () => this.destroy(false), this);
        window.connectObject(
            'notify::title', () => this._name(),
            'notify::fullscreen', () => this._layoutSoon(),
            'position-changed', () => this._layoutSoon(), this);
        this._pointer = global.backend.get_cursor_tracker();
        this._pointer.connectObject('position-invalidated', () => this._follow(), this);
        this._name();
        this._makeRoom();
        this._layout();
    }

    destroy(alive = true) {
        if (!this._window)
            return;
        this._pointer.disconnectObject(this);
        this._window.disconnectObject(this);
        for (const timer of [this._hideTimer, this._focusTimer].filter(Boolean))
            GLib.source_remove(timer);
        if (this._later)
            global.compositor.get_laters().remove(this._later);
        this._hideTimer = this._focusTimer = this._later = 0;
        if (alive) {
            this._actor.disconnectObject(this);
            this._screen?.remove_effect(this._effect);
            this._body.destroy();
            this._bar.destroy();
        }
        this._window = this._actor = this._screen = this._keyboard = null;
    }

    _button(icon_name, accessible_name, onClick) {
        const button = new St.Button({
            style_class: 'riu-phone-button', accessible_name, can_focus: false, y_align: Clutter.ActorAlign.CENTER,
            child: new St.Icon({icon_name, style_class: 'riu-phone-icon'}),
        });
        button.connect('clicked', onClick);
        return button;
    }

    _name() {
        this._title.text = this._window.title ?? '';
    }

    /** Once, when it opens: small enough that the body and the bar fit on the screen */
    _makeRoom() {
        const area = this._window.get_work_area_current_monitor();
        const box = fit(this._window.get_frame_rect(), area, BEZEL, BAR + GAP);
        this._window.move_resize_frame(false, box.x, box.y, box.width, box.height);
    }

    _layoutSoon() {
        this._later ||= global.compositor.get_laters().add(Meta.LaterType.BEFORE_REDRAW, () => {
            this._later = 0;
            this._layout();
            return GLib.SOURCE_REMOVE;
        });
    }

    _layout() {
        const framed = !this._window.is_fullscreen();
        const {width, height} = this._actor;
        const screen = this._actor.get_children().find(c => c !== this._body && c !== this._bar);
        if (screen !== this._screen || !framed)
            this._screen?.remove_effect(this._effect);
        this._screen = framed ? screen : null;
        if (this._screen && !this._effect.get_actor())
            this._screen.add_effect(this._effect);
        this._body.visible = framed;
        if (!framed) {
            this._bar.hide();
            return;
        }
        const radius = Math.round(Math.min(width, height) * ROUND);
        this._effect.resize(width, height, radius);
        this._body.set_position(-BEZEL, -BEZEL);
        this._body.set_size(width + 2 * BEZEL, height + 2 * BEZEL);
        this._body.set_style(`border-radius: ${radius + BEZEL}px;`);
        const area = this._window.get_work_area_current_monitor();
        this._bar.set_position(-BEZEL, barTop(this._actor.y, area.y, BEZEL, BAR + GAP));
        this._bar.width = width + 2 * BEZEL;
    }

    _follow() {
        if (this._window.minimized || this._window.is_fullscreen())
            return;
        const [x, y] = global.get_pointer();
        const near = revealsBar(x - this._actor.x, y - this._actor.y, this._actor.width, this._bar.y, BEZEL, this._bar.visible ? BAR : 0);
        if (near) {
            if (this._hideTimer)
                GLib.source_remove(this._hideTimer);
            this._hideTimer = 0;
            if (!this._shown && this._isOnTop(x, y))
                this._show(true);
        } else if (this._shown) {
            this._hideTimer ||= GLib.timeout_add(GLib.PRIORITY_DEFAULT, HIDE_AFTER, () => {
                this._hideTimer = 0;
                this._show(false);
                return GLib.SOURCE_REMOVE;
            });
        }
    }

    /** Not through another window that lies over the phone */
    _isOnTop(x, y) {
        const hit = global.stage.get_actor_at_pos(Clutter.PickMode.REACTIVE, x, y);
        return Boolean(hit) && this._actor.contains(hit);
    }

    _show(shown) {
        this._shown = shown;
        this._bar.show();
        this._bar.ease({
            opacity: shown ? 255 : 0,
            duration: 140,
            mode: Clutter.AnimationMode.EASE_OUT_QUAD,
            onComplete: () => (this._bar.visible = this._shown),
        });
    }

    _corner(event) {
        const [x, y] = event.get_coords();
        return cornerAt(x - this._actor.x, y - this._actor.y, this._actor.width, this._actor.height, Math.min(this._actor.width, this._actor.height) * ROUND);
    }

    _pointAtCorner(event) {
        const {CursorType} = Clutter;
        const cursors = {nw: CursorType.NW_RESIZE, ne: CursorType.NE_RESIZE, sw: CursorType.SW_RESIZE, se: CursorType.SE_RESIZE};
        this._body.set_cursor_type(cursors[this._corner(event)] ?? CursorType.DEFAULT);
        return Clutter.EVENT_PROPAGATE;
    }

    _grab(event, op = Meta.GrabOp.MOVING) {
        if (event.get_button() !== Clutter.BUTTON_PRIMARY)
            return Clutter.EVENT_PROPAGATE;
        const [x, y] = event.get_coords();
        const sprite = global.stage.get_context().get_backend().get_sprite(global.stage, event);
        this._window.raise();
        this._window.focus(event.get_time());
        this._window.begin_grab_op(op, sprite, event.get_time(), new Graphene.Point({x, y}));
        return Clutter.EVENT_STOP;
    }

    /** Alt and a key, typed into the window as soon as it has the focus. */
    _press(key) {
        if (this._focusTimer)
            GLib.source_remove(this._focusTimer);
        this._focusTimer = 0;
        if (this._window.has_focus()) {
            this._type(key);
            return;
        }
        this._window.activate(global.get_current_time());
        let tries = 25;
        this._focusTimer = GLib.timeout_add(GLib.PRIORITY_DEFAULT, 20, () => {
            const ready = this._window.has_focus();
            if (!ready && --tries > 0)
                return GLib.SOURCE_CONTINUE;
            this._focusTimer = 0;
            if (ready)
                this._type(key);
            return GLib.SOURCE_REMOVE;
        });
    }

    _type(key) {
        const time = GLib.get_monotonic_time();
        [[ALT, 1], [key, 1], [key, 0], [ALT, 0]].forEach(([code, state]) => this._keyboard.notify_key(time, code, state));
    }
}

/** Frames every mirror window, also those that are already open. */
export class Mirrors {
    constructor() {
        this._frames = new Map();
        global.window_manager.connectObject('map', (_, actor) => this._add(actor), this);
        global.get_window_actors().forEach(actor => this._add(actor));
        GLib.file_set_contents(MARK, '');
    }

    destroy() {
        GLib.unlink(MARK);
        global.window_manager.disconnectObject(this);
        for (const [actor, frame] of this._frames) {
            actor.disconnectObject(this);
            frame.destroy();
        }
        this._frames.clear();
    }

    _add(actor) {
        const window = actor.meta_window;
        if (window?.get_wm_class() !== APP_ID || this._frames.has(actor))
            return;
        this._frames.set(actor, new Frame(window, actor));
        actor.connectObject('destroy', () => this._frames.delete(actor), this);
    }
}
