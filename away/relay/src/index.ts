/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
import { DurableObject } from "cloudflare:workers";

/**
 * Two seats, one for the phone and one for the laptop. What one sends, the other gets.
 * The content is sealed between the two devices, so nothing here can read or change it unnoticed.
 *
 * Text messages come from the relay: {"v":1,"link":<number>} while both are here, {"v":1,"link":null} otherwise.
 * A device whose seat was taken by a newer call gets {"v":1,"link":null,"replaced":true} and has to hang up.
 * Binary messages go to the other seat. They start with the link number (4 bytes, big-endian), so that
 * nothing meant for an earlier connection reaches a new one.
 */
export interface Env {
  LINK: DurableObjectNamespace<Link>;
  /** SHA-256 fingerprints of the two client certificates. A seat without one stays closed. */
  PHONE_CERT?: string;
  LAPTOP_CERT?: string;
  /** Anything but "yes" closes the relay for everybody. */
  ENABLED?: string;
}

type Seat = "phone" | "laptop";
interface Place { seat: Seat; link: number | null }

const SEATS: readonly Seat[] = ["phone", "laptop"];
const MAX_MESSAGE = 64 * 1024;
const REPLACED = 4001;

function fingerprint(text: string | undefined): string | null {
  const hex = (text ?? "").replaceAll(":", "").trim().toLowerCase();
  return /^[0-9a-f]{64}$/.test(hex) ? hex : null;
}

/** The certificate alone decides who somebody is. Anything unclear is nobody. */
export function seatOf(cf: IncomingRequestCfProperties | undefined, env: Omit<Env, "LINK">): Seat | null {
  if (env.ENABLED !== "yes") return null;
  const tls = cf?.tlsClientAuth;
  if (!tls || tls.certPresented !== "1" || tls.certVerified !== "SUCCESS" || tls.certRevoked !== "0") return null;
  const caller = fingerprint(tls.certFingerprintSHA256);
  const phone = fingerprint(env.PHONE_CERT);
  const laptop = fingerprint(env.LAPTOP_CERT);
  if (!caller || phone === laptop) return null;
  return caller === phone ? "phone" : caller === laptop ? "laptop" : null;
}

export default {
  async fetch(request, env) {
    const seat = seatOf(request.cf, env);
    // The same answer for every stranger, without a hint about what is missing.
    if (!seat) return new Response(null, { status: 403 });
    if (new URL(request.url).pathname !== "/v1") return new Response(null, { status: 404 });
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") return new Response(null, { status: 426 });
    const link = env.LINK.get(env.LINK.idFromName("link"), { locationHint: "apac" });
    return link.fetch("https://link/", { headers: { Upgrade: "websocket", "X-Seat": seat } });
  },
} satisfies ExportedHandler<Env>;

export class Link extends DurableObject<Env> {
  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    // Answered without waking up, so a waiting laptop costs nothing.
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
  }

  /** Reached only through the check above: an object has no address of its own. */
  override async fetch(request: Request): Promise<Response> {
    const seat = SEATS.find((s) => s === request.headers.get("X-Seat"));
    if (!seat) return new Response(null, { status: 403 });
    // The newest call wins. The old one is often a dead line that nobody closed.
    for (const old of this.ctx.getWebSockets(seat)) {
      old.serializeAttachment({ seat, link: null } satisfies Place);
      // The close alone can take 10 s to arrive, until this object goes to sleep.
      if (old.readyState === WebSocket.OPEN) old.send(JSON.stringify({ v: 1, link: null, replaced: true }));
      old.close(REPLACED, "replaced");
    }
    const { 0: client, 1: server } = new WebSocketPair();
    this.ctx.acceptWebSocket(server, [seat]);
    server.serializeAttachment({ seat, link: null } satisfies Place);
    this.introduce(server);
    return new Response(null, { status: 101, webSocket: client });
  }

  /** Gives both a new link number, or tells the one that is here that it is alone. */
  private introduce(newest: WebSocket) {
    const { seat } = place(newest);
    const other = this.inSeat(seat === "phone" ? "laptop" : "phone");
    const link = other ? crypto.getRandomValues(new Uint32Array(1))[0]! : null;
    for (const ws of other ? [newest, other] : [newest]) tell(ws, link);
  }

  private inSeat(seat: Seat): WebSocket | undefined {
    return this.ctx.getWebSockets(seat).findLast((ws) => ws.readyState === WebSocket.OPEN);
  }

  override webSocketMessage(ws: WebSocket, message: string | ArrayBuffer) {
    if (typeof message === "string" || message.byteLength < 4) return ws.close(1003, "binary only");
    if (message.byteLength > MAX_MESSAGE) return ws.close(1009, "too big");
    const { seat, link } = place(ws);
    if (link === null || new DataView(message).getUint32(0) !== link) return; // meant for a link that is over
    const other = this.inSeat(seat === "phone" ? "laptop" : "phone");
    if (other && place(other).link === link) other.send(message);
  }

  override webSocketClose(ws: WebSocket) {
    this.left(ws);
  }

  override webSocketError(ws: WebSocket) {
    this.left(ws);
  }

  private left(ws: WebSocket) {
    const { seat, link } = place(ws);
    if (link === null) return; // was alone, or replaced
    const other = this.inSeat(seat === "phone" ? "laptop" : "phone");
    if (other && place(other).link === link) tell(other, null);
  }
}

function place(ws: WebSocket): Place {
  return ws.deserializeAttachment() as Place;
}

function tell(ws: WebSocket, link: number | null) {
  ws.serializeAttachment({ ...place(ws), link } satisfies Place);
  ws.send(JSON.stringify({ v: 1, link }));
}
