/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
// LAB ONLY. NEVER DEPLOY THIS. It lets in anybody who asks for a seat, without any certificate.
// There is on purpose no wrangler configuration here: only ../relay.mjs starts it, on 127.0.0.1.
// As a second guard it answers only requests that were made to 127.0.0.1.
import type { Env } from "../../relay/src/index";

export { Link } from "../../relay/src/index";

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.hostname !== "127.0.0.1" || url.pathname !== "/v1") return new Response(null, { status: 404 });
    // What the real door answers to a stranger, and what Cloudflare answers above its daily limit.
    const refuse = url.searchParams.get("refuse") ?? request.headers.get("X-Lab-Refuse");
    if (refuse === "403" || refuse === "429") return new Response(null, { status: Number(refuse) });
    const seat = url.searchParams.get("seat");
    if (seat !== "phone" && seat !== "laptop") return new Response("seat=phone or seat=laptop\n", { status: 400 });
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") return new Response(null, { status: 426 });
    const link = env.LINK.get(env.LINK.idFromName("link"));
    return link.fetch("https://link/", { headers: { Upgrade: "websocket", "X-Seat": seat } });
  },
} satisfies ExportedHandler<Env>;
