/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
// Proves that the lab itself works: node --test test.mjs
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { createHash, randomBytes } from "node:crypto";
import { once } from "node:events";
import http from "node:http";
import net from "node:net";
import { createInterface } from "node:readline";
import { after, before, describe, it } from "node:test";
import { setTimeout as sleep } from "node:timers/promises";
import { fileURLToPath } from "node:url";

import { startLine } from "./line.mjs";
import { startRelay } from "./relay.mjs";

/** One device: remembers what it got and lets a test wait for the next message. */
class Device {
  got = [];
  wake = () => {};

  constructor(url) {
    this.ws = new WebSocket(url);
    this.ws.binaryType = "arraybuffer";
    this.ws.onmessage = ({ data }) => {
      this.got.push(typeof data === "string" ? data : Buffer.from(data));
      this.wake();
    };
    this.closed = new Promise((done) => { this.ws.onclose = done; });
    this.ws.onerror = () => {};
  }

  async next(ms = 3000) {
    if (!this.got.length) {
      let timer;
      await new Promise((done) => { this.wake = done; timer = setTimeout(done, ms); });
      clearTimeout(timer);
    }
    return this.got.shift() ?? null;
  }

  async link() {
    return JSON.parse(await this.next()).link;
  }
}

function framed(link, data) {
  const out = Buffer.alloc(4 + data.length);
  out.writeUInt32BE(link);
  out.set(data, 4);
  return out;
}

/** Phone and laptop, each over its own line. */
async function pair(relay, options = {}) {
  const lines = [await startLine({ to: `127.0.0.1:${relay.port}`, ...options }), await startLine({ to: `127.0.0.1:${relay.port}`, ...options })];
  const laptop = new Device(`ws://127.0.0.1:${lines[1].port}/v1?seat=laptop`);
  assert.equal(await laptop.link(), null);
  const phone = new Device(`ws://127.0.0.1:${lines[0].port}/v1?seat=phone`);
  const link = await phone.link();
  assert.equal(typeof link, "number");
  assert.equal(await laptop.link(), link);
  const close = () => Promise.all(lines.map((line) => line.close()));
  return { phone, laptop, link, lines, close };
}

async function took(from, to, link) {
  const start = performance.now();
  from.ws.send(framed(link, Buffer.from("x")));
  assert.notEqual(await to.next(), null);
  return performance.now() - start;
}

describe("relay and lines", () => {
  let relay;
  before(async () => { relay = await startRelay(); });
  after(() => relay.dispose());

  it("passes a message through, both ways", async () => {
    const { phone, laptop, link, close } = await pair(relay);
    try {
      for (const [from, to] of [[phone, laptop], [laptop, phone]]) {
        const sent = framed(link, randomBytes(16 * 1024));
        from.ws.send(sent);
        assert.deepEqual(await to.next(), sent);
      }
      phone.ws.send("ping");
      assert.equal(await phone.next(), "pong");
    } finally {
      await close();
    }
  });

  it("MUST fail: a message with a wrong link number does not arrive", async () => {
    const { phone, laptop, link, close } = await pair(relay);
    try {
      phone.ws.send(framed((link + 1) >>> 0, Buffer.from("wrong")));
      assert.equal(await laptop.next(500), null);
      // The way itself is open: the right number arrives.
      phone.ws.send(framed(link, Buffer.from("right")));
      assert.deepEqual(await laptop.next(), framed(link, Buffer.from("right")));
    } finally {
      await close();
    }
  });

  it("really applies the delay", async () => {
    const fast = await pair(relay);
    try {
      assert.ok((await took(fast.phone, fast.laptop, fast.link)) < 250);
    } finally {
      await fast.close();
    }
    const slow = await pair(relay, { delay: 150 });
    try {
      // 150 ms on each of the two lines
      const ms = await took(slow.phone, slow.laptop, slow.link);
      assert.ok(ms >= 295 && ms < 1500, `${ms} ms`);
    } finally {
      await slow.close();
    }
  });

  it("stops all traffic while stalled, keeps the connection, and goes on in order", async () => {
    const { phone, laptop, link, lines, close } = await pair(relay);
    try {
      assert.ok(lines[0].command("stall"));
      const sent = [1, 2, 3].map((n) => framed(link, Buffer.from([n])));
      for (const message of sent) phone.ws.send(message);
      assert.equal(await laptop.next(700), null);
      assert.equal(phone.ws.readyState, WebSocket.OPEN);
      assert.ok(lines[0].command("ok"));
      for (const message of sent) assert.deepEqual(await laptop.next(), message);
    } finally {
      await close();
    }
  });

  it("ends a timed stall by itself, and cuts", async () => {
    const { phone, laptop, link, lines, close } = await pair(relay);
    try {
      lines[1].command("stall 0.4");
      assert.ok((await took(phone, laptop, link)) >= 350);
      lines[0].command("cut");
      await phone.closed;
      assert.equal(await laptop.link(), null);
      assert.equal(lines[0].command("stall soon"), false);
      assert.equal(lines[0].command("fly"), false);
    } finally {
      await close();
    }
  });

  it("refuses like the real relay, and only answers at 127.0.0.1", async () => {
    const status = (path, headers = {}) => new Promise((done, failed) => {
      const request = http.get({ host: "127.0.0.1", port: relay.port, path, headers: { Connection: "Upgrade", Upgrade: "websocket", ...headers } });
      request.on("response", (response) => { response.resume(); done(response.statusCode); });
      request.on("upgrade", (response, socket) => { socket.destroy(); done(response.statusCode); });
      request.on("error", failed);
    });
    assert.equal(await status("/v1?seat=phone&refuse=403"), 403);
    assert.equal(await status("/v1?seat=laptop&refuse=429"), 429);
    assert.equal(await status("/v1?seat=laptop", { "X-Lab-Refuse": "429" }), 429);
    assert.equal(await status("/v1"), 400);
    assert.equal(await status("/v1?seat=phone", { Host: "relay.invalid" }), 404);
  });
});

describe("the line alone", () => {
  async function through(options) {
    const server = net.createServer();
    await new Promise((done) => server.listen(0, "127.0.0.1", done));
    const line = await startLine({ to: `127.0.0.1:${server.address().port}`, ...options });
    const arrived = once(server, "connection");
    const from = net.connect(line.port, "127.0.0.1");
    const [to] = await arrived;
    const close = async () => {
      from.destroy();
      to.destroy();
      await line.close();
      server.close();
    };
    return { from, to, line, close };
  }

  const digest = async (stream) => {
    const hash = createHash("sha256");
    for await (const part of stream) hash.update(part);
    return hash.digest("hex");
  };

  it("applies back pressure, and loses and reorders nothing", async () => {
    const { from, to, close } = await through({ delay: 5, jitter: 20, buffer: 64 });
    try {
      to.pause();
      const data = randomBytes(32 * 1024 * 1024);
      from.end(data);
      await sleep(700);
      // The other end reads nothing, so most of it must still wait at the sender.
      assert.ok(from.writableLength > data.length / 2, `${from.writableLength} waiting`);
      assert.equal(await digest(to), createHash("sha256").update(data).digest("hex"));
    } finally {
      await close();
    }
  });

  it("keeps to the rate", async () => {
    const { from, to, close } = await through({ rate: 1000 });
    try {
      const start = performance.now();
      from.end(randomBytes(100_000)); // 0.8 s at 1000 kbit/s
      await digest(to);
      const ms = performance.now() - start;
      assert.ok(ms > 700 && ms < 2500, `${ms} ms`);
    } finally {
      await close();
    }
  });

  it("refuses a target that is not on this laptop", async () => {
    await assert.rejects(startLine({ to: "relay.invalid:443" }));
  });
});

describe("run.sh", () => {
  it("prints two addresses, takes commands, and leaves nothing behind after Ctrl-C", { timeout: 30_000 }, async () => {
    const child = spawn(fileURLToPath(new URL("run.sh", import.meta.url)), [], { detached: true, stdio: ["pipe", "pipe", "pipe"] });
    const alive = () => {
      try {
        return process.kill(-child.pid, 0);
      } catch {
        return false;
      }
    };
    try {
      const out = createInterface({ input: child.stdout })[Symbol.asyncIterator]();
      const urls = [(await out.next()).value, (await out.next()).value].map((text) => text.split(/\s+/)[1]);
      const laptop = new Device(urls[1]);
      assert.equal(await laptop.link(), null);
      const phone = new Device(urls[0]);
      const link = await phone.link();
      assert.equal(await laptop.link(), link);
      const errors = createInterface({ input: child.stderr })[Symbol.asyncIterator]();
      child.stdin.write("phone stall\n");
      assert.equal((await errors.next()).value, "phone: stalled until ok");
      phone.ws.send(framed(link, Buffer.from("x")));
      assert.equal(await laptop.next(500), null);
      child.stdin.write("ok\n");
      assert.deepEqual(await laptop.next(), framed(link, Buffer.from("x")));

      const exit = once(child, "exit");
      process.kill(-child.pid, "SIGINT"); // what Ctrl-C does: the whole group
      await exit;
      for (let i = 0; i < 50 && alive(); i++) await sleep(100);
      assert.equal(alive(), false);
    } finally {
      if (alive()) process.kill(-child.pid, "SIGKILL");
    }
  });
});
