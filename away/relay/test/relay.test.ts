/*
 * SPDX-FileCopyrightText: 2026 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
import { execFileSync } from "node:child_process";
import { createHash, randomBytes } from "node:crypto";
import { once } from "node:events";
import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Duplex } from "node:stream";
import * as tls from "node:tls";
import { Miniflare, type WebSocket } from "miniflare";
import { afterAll, beforeAll, beforeEach, afterEach, describe, expect, it } from "vitest";

const PHONE = "aa".repeat(32);
const LAPTOP = "bb".repeat(32);
const good = { certPresented: "1", certVerified: "SUCCESS", certRevoked: "0" };
const cert = (certFingerprintSHA256: string, more = {}) => ({ ...good, certFingerprintSHA256, ...more });

const start = (settings: Record<string, string>) =>
  new Miniflare({
    workers: [{
      config: {
        name: "relay",
        compatibilityDate: "2026-12-01",
        manifest: { mainModule: "index.js", modulesRoot: "/", modules: { "index.js": { type: "esm", contents: readFileSync("dist/index.js", "utf8") } } },
        env: {
          LINK: { type: "durable-object", worker: "relay", exportName: "Link" },
          ...Object.fromEntries(Object.entries(settings).map(([k, value]) => [k, { type: "text" as const, value }])),
        },
        exports: { Link: { type: "durable-object", storage: "sqlite" } },
      },
    }],
  });

const call = (mf: Miniflare, tlsClientAuth: object | undefined, path = "/v1", headers: Record<string, string> = { Upgrade: "websocket" }) =>
  mf.dispatchFetch(`https://relay.test${path}`, { headers, cf: { tlsClientAuth } as never });

/** One device: remembers what it got and lets a test wait for the next message. */
class Device {
  private readonly got: (string | Uint8Array)[] = [];
  private wake = () => {};
  closed: number | null = null;
  onData: ((d: Uint8Array) => void) | null = null;

  constructor(readonly ws: WebSocket) {
    ws.addEventListener("message", ({ data }) => {
      const item = typeof data === "string" ? data : new Uint8Array(data as ArrayBuffer);
      if (this.onData && typeof item !== "string") return this.onData(item);
      this.got.push(item);
      this.wake();
    });
    ws.addEventListener("close", (e) => { this.closed = e.code; this.wake(); });
    ws.accept();
  }

  async next(ms = 2000): Promise<string | Uint8Array | null> {
    const end = Date.now() + ms;
    while (!this.got.length && this.closed === null && Date.now() < end) {
      await new Promise<void>((done) => { this.wake = done; setTimeout(done, end - Date.now()); });
    }
    return this.got.shift() ?? null;
  }

  async link(): Promise<number | null> {
    const text = await this.next();
    if (typeof text !== "string") throw new Error(`expected a state, got ${String(text)}`);
    const state = JSON.parse(text) as { v: number; link: number | null };
    expect(state.v).toBe(1);
    return state.link;
  }

  async gone() {
    while (this.closed === null) if ((await this.next()) === null && this.closed === null) throw new Error("still open");
    return this.closed;
  }
}

function framed(link: number, data: Uint8Array): Uint8Array<ArrayBuffer> {
  const out = new Uint8Array(4 + data.length);
  new DataView(out.buffer).setUint32(0, link);
  out.set(data, 4);
  return out;
}

describe("the door", () => {
  let mf: Miniflare;
  beforeAll(() => { mf = start({ PHONE_CERT: PHONE, LAPTOP_CERT: LAPTOP.toUpperCase().match(/../g)!.join(":"), ENABLED: "yes" }); });
  afterAll(() => mf.dispose());

  it.each([
    ["no certificate", undefined],
    ["an empty certificate", {}],
    ["another certificate", cert("cc".repeat(32))],
    ["no fingerprint", { ...good }],
    ["an empty fingerprint", cert("")],
    ["a self-signed copy", cert(PHONE, { certVerified: "FAILED:self signed certificate" })],
    ["a revoked certificate", cert(PHONE, { certRevoked: "1" })],
    ["a certificate that was not shown", cert(PHONE, { certPresented: "0" })],
  ])("refuses %s", async (_, auth) => {
    const res = await call(mf, auth);
    expect(res.status).toBe(403);
    expect(await res.text()).toBe("");
  });

  it("does not believe a header", async () => {
    const res = await call(mf, undefined, "/v1", { Upgrade: "websocket", "X-Seat": "phone", "Cf-Client-Cert-Sha256": PHONE });
    expect(res.status).toBe(403);
  });

  it("lets both devices in, and only as WebSocket at one address", async () => {
    for (const who of [PHONE, LAPTOP]) {
      const res = await call(mf, cert(who));
      expect(res.status).toBe(101);
      new Device(res.webSocket!).ws.close();
    }
    expect((await call(mf, cert(PHONE), "/")).status).toBe(404);
    expect((await call(mf, cert(PHONE), "/v1", {})).status).toBe(426);
  });
});

it.each([
  ["nothing is set", {}],
  ["it is switched off", { PHONE_CERT: PHONE, LAPTOP_CERT: LAPTOP, ENABLED: "no" }],
  ["the switch is missing", { PHONE_CERT: PHONE, LAPTOP_CERT: LAPTOP }],
  ["both seats have the same certificate", { PHONE_CERT: PHONE, LAPTOP_CERT: PHONE, ENABLED: "yes" }],
  ["the fingerprint is damaged", { PHONE_CERT: PHONE.slice(2), LAPTOP_CERT: LAPTOP, ENABLED: "yes" }],
])("lets nobody in when %s", async (_, bindings) => {
  const mf = start(bindings);
  try {
    for (const auth of [cert(PHONE), cert(PHONE.slice(2)), cert(""), undefined]) expect((await call(mf, auth)).status).toBe(403);
  } finally {
    await mf.dispose();
  }
});

describe("the two seats", () => {
  let mf: Miniflare;
  const sit = async (who: string) => new Device((await call(mf, cert(who))).webSocket!);
  beforeEach(() => { mf = start({ PHONE_CERT: PHONE, LAPTOP_CERT: LAPTOP, ENABLED: "yes" }); });
  afterEach(() => mf.dispose());

  async function pair() {
    const laptop = await sit(LAPTOP);
    expect(await laptop.link()).toBeNull();
    const phone = await sit(PHONE);
    const link = await phone.link();
    expect(link).toBeTypeOf("number");
    expect(await laptop.link()).toBe(link);
    return { laptop, phone, link: link! };
  }

  it("passes data on unchanged, both ways and in order", async () => {
    const { laptop, phone, link } = await pair();
    for (const [from, to] of [[phone, laptop], [laptop, phone]] as const) {
      const sent = [randomBytes(1), randomBytes(16 * 1024), randomBytes(64 * 1024 - 4)].map((d) => framed(link, d));
      for (const m of sent) from.ws.send(m);
      for (const m of sent) expect(Buffer.compare((await to.next()) as Uint8Array, m)).toBe(0);
    }
  });

  it("never sends a message back to its sender or to somebody alone", async () => {
    const { laptop, phone, link } = await pair();
    phone.ws.send(framed(link, randomBytes(8)));
    expect(await phone.next(200)).toBeNull();
    laptop.ws.close(1000);
    expect(await phone.link()).toBeNull();
    phone.ws.send(framed(link, randomBytes(8)));
    expect(await phone.next(200)).toBeNull();
    expect(phone.closed).toBeNull();
  });

  it("gives the seat to the newest call and starts a new link", async () => {
    const { laptop, phone, link } = await pair();
    const again = await sit(PHONE);
    const fresh = await again.link();
    expect(fresh).not.toBe(link);
    expect(await laptop.link()).toBe(fresh);
    expect(await phone.next(500)).toBe('{"v":1,"link":null,"replaced":true}');
    phone.ws.send(framed(link, new Uint8Array([9])));
    phone.ws.send(framed(fresh!, new Uint8Array([9])));
    expect(await laptop.next(300), "the old call can neither end the new link nor send into it").toBeNull();
    laptop.ws.send(framed(fresh!, new Uint8Array([7])));
    expect(await again.next()).toEqual(framed(fresh!, new Uint8Array([7])));
  });

  it("drops what was meant for an earlier link", async () => {
    const { laptop, link } = await pair();
    const again = await sit(PHONE);
    const fresh = await again.link();
    laptop.ws.send(framed(link, new Uint8Array([1])));
    laptop.ws.send(framed(fresh!, new Uint8Array([2])));
    expect(await again.next()).toEqual(framed(fresh!, new Uint8Array([2])));
  });

  it("ends calls that break the rules", async () => {
    for (const [bad, code] of [[new Uint8Array(3), 1003], ["hello", 1003], [new Uint8Array(64 * 1024 + 1), 1009]] as const) {
      const phone = await sit(PHONE);
      await phone.link();
      phone.ws.send(bad);
      expect(await phone.gone()).toBe(code);
    }
  });

  it("answers a ping", async () => {
    const laptop = await sit(LAPTOP);
    await laptop.link();
    laptop.ws.send("ping");
    expect(await laptop.next()).toBe("pong");
  });

  it("carries TLS 1.3 between the devices, and a changed byte ends it", async () => {
    const dir = mkdtempSync(join(tmpdir(), "relay-"));
    const make = (name: string) => {
      execFileSync("openssl", ["req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:P-256", "-nodes", "-days", "2",
        "-subj", `/CN=${name}`, "-keyout", join(dir, `${name}.key`), "-out", join(dir, `${name}.crt`)], { stdio: "ignore" });
      return { key: readFileSync(join(dir, `${name}.key`)), cert: readFileSync(join(dir, `${name}.crt`)) };
    };
    const [forPhone, forLaptop, forStranger] = [make("phone"), make("laptop"), make("stranger")];
    rmSync(dir, { recursive: true });

    async function secure(client: typeof forPhone, damage: boolean) {
      const laptop = await sit(LAPTOP);
      const phone = await sit(PHONE);
      const link = (await phone.link())!;
      const wire = (d: Device, touch = (_: Uint8Array) => {}) => {
        const s = new Duplex({
          read() {},
          write(chunk: Buffer, _, done) {
            for (let i = 0; i < chunk.length; i += 16384) d.ws.send(framed(link, chunk.subarray(i, i + 16384)));
            done();
          },
        });
        d.onData = (m) => { touch(m); s.push(Buffer.from(m.subarray(4))); };
        return s;
      };
      let ready = false;
      const door = tls.createServer({ ...forLaptop, ca: [forPhone.cert], requestCert: true, rejectUnauthorized: true, minVersion: "TLSv1.3" });
      const opened = once(door, "secureConnection").then(([s]) => { ready = true; return s as tls.TLSSocket; });
      const refused = once(door, "tlsClientError").then(([e]) => e as Error);
      door.emit("connection", wire(laptop, (m) => { if (damage && ready) m[m.length - 1]! ^= 1; }));
      const caller = tls.connect({ socket: wire(phone), ...client, ca: [forLaptop.cert], minVersion: "TLSv1.3", checkServerIdentity: () => undefined });
      caller.on("error", () => {});
      return { caller, result: await Promise.race([opened, refused]) };
    }

    const ok = await secure(forPhone, false);
    const file = randomBytes(3 * 1024 * 1024);
    const hash = createHash("sha256");
    ok.caller.end(file);
    for await (const part of ok.result as tls.TLSSocket) hash.update(part as Buffer);
    expect(hash.digest("hex")).toBe(createHash("sha256").update(file).digest("hex"));

    // A stolen relay certificate is not enough: the pairing certificate is missing.
    expect((await secure(forStranger, false)).result).toBeInstanceOf(Error);

    const damaged = await secure(forPhone, true);
    const failed = once(damaged.result as tls.TLSSocket, "error");
    damaged.caller.write("x");
    expect((await failed)[0]).toBeInstanceOf(Error);
  }, 20_000);
});
