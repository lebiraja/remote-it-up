// SPDX-FileCopyrightText: 2026 Lebi
// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only

import Gio from 'gi://Gio';
import GdkPixbuf from 'gi://GdkPixbuf';
import GLib from 'gi://GLib';

const SHRINK = 24; // the wallpaper is drawn this much smaller and stretched again, which blurs it

/** The part of a "zoom" wallpaper behind a box, in fractions of the picture. */
export function cropBehind(picture, monitor, box) {
    const scale = Math.max(monitor.width / picture.width, monitor.height / picture.height);
    const [w, h] = [picture.width * scale, picture.height * scale];
    return {
        x: ((w - monitor.width) / 2 + box.x) / w,
        y: ((h - monitor.height) / 2 + box.y) / h,
        width: box.width / w,
        height: box.height / h,
    };
}

/**
 * Blurs the wallpaper behind a box once and keeps it as a small picture. A live blur
 * would be drawn again by the graphics card whenever something near it changes.
 * Resolves to the picture's file, or null if the wallpaper cannot be read.
 */
export async function blurredWallpaper(source, monitor, box, cancellable, name) {
    const stream = await new Promise((resolve, reject) => source.read_async(GLib.PRIORITY_LOW, cancellable, (f, r) => {
        try {
            resolve(f.read_finish(r));
        } catch (e) {
            reject(e);
        }
    }));
    const small = await new Promise((resolve, reject) => GdkPixbuf.Pixbuf.new_from_stream_at_scale_async(stream,
        Math.round(monitor.width / 4), -1, true, cancellable, (_o, r) => {
            try {
                resolve(GdkPixbuf.Pixbuf.new_from_stream_finish(r));
            } catch (e) {
                reject(e);
            }
        }));
    stream.close_async(GLib.PRIORITY_LOW, null, null);

    const crop = cropBehind(small, monitor, box);
    const clamp = (v, max) => Math.min(Math.max(Math.round(v), 0), max);
    const x = clamp(crop.x * small.width, small.width - 1);
    const y = clamp(crop.y * small.height, small.height - 1);
    const part = small.new_subpixbuf(x, y,
        Math.max(1, clamp(crop.width * small.width, small.width - x)),
        Math.max(1, clamp(crop.height * small.height, small.height - y)));
    const {BILINEAR, HYPER} = GdkPixbuf.InterpType;
    const tiny = part.scale_simple(Math.max(2, Math.round(box.width / SHRINK)), Math.max(2, Math.round(box.height / SHRINK)), BILINEAR);
    // In two steps, so that the small squares do not show
    const soft = tiny.scale_simple(Math.round(box.width / 6), Math.round(box.height / 6), HYPER)
        .scale_simple(Math.round(box.width), Math.round(box.height), BILINEAR);

    const dir = GLib.build_filenamev([GLib.get_user_cache_dir(), 'remote-it-up']);
    GLib.mkdir_with_parents(dir, 0o700);
    // St remembers pictures by name, so a new one needs a new name
    const file = Gio.File.new_for_path(GLib.build_filenamev([dir, `${name}-${GLib.get_monotonic_time()}.png`]));
    soft.savev(file.get_path(), 'png', [], []);
    return file;
}

/** Deletes the pictures with the same name made before `keep`, also those of earlier logins. */
export function forgetOthers(keep) {
    const dir = keep.get_parent();
    const series = keep.get_basename().replace(/\d+\.png$/, '');
    for (const info of dir.enumerate_children('standard::name', Gio.FileQueryInfoFlags.NONE, null)) {
        const name = info.get_name();
        if (name.startsWith(series) && name !== keep.get_basename())
            dir.get_child(name).delete_async(GLib.PRIORITY_LOW, null, null);
    }
}
