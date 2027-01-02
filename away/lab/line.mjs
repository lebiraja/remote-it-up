/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
// A bad line: a TCP proxy on 127.0.0.1 that delays, slows, stalls and cuts. Bytes keep their order.
//   node line.mjs --to 127.0.0.1:8787 [--listen 0] [--delay ms] [--jitter ms] [--rate kbit/s]
//                 [--cut-every s] [--stall-at s] [--stall-for s] [--buffer KB]
// Commands on stdin: stall [s] | cut | ok | delay <ms> | jitter <ms> | rate <kbit/s>
import net from "node:net";
import { createInterface } from "node:readline";
import { fileURLToPath } from "node:url";
import { parseArgs } from "node:util";

const LOOPBACK = "127.0.0.1";
const SEGMENT = 1460; // with a rate, bytes leave in pieces of this size
const SETTINGS = ["delay", "jitter", "rate"];

/** One direction of one connection. Holds bytes until their time has come. */
class Pipe {
  queue = [];
  queued = 0;
  last = 0;
  timer = null;

  constructor(line, way, from, to) {
    Object.assign(this, { line, way, from, to });
    from.on("data", (data) => {
      const size = line.rate ? SEGMENT : data.length;
      for (let i = 0; i < data.length; i += size) this.add(data.subarray(i, i + size));
      if (this.full()) from.pause();
    });
    from.on("end", () => this.add(null));
    to.on("drain", () => this.more());
  }

  full() {
    return this.queued + this.to.writableLength > this.line.buffer;
  }

  more() {
    if (!this.full()) this.from.resume();
  }

  /** `data` null is the end of this direction, "abort" a connection that broke. */
  add(data) {
    const { delay, jitter } = this.line;
    // Never before what came earlier, whatever the chance says.
    this.last = Math.max(this.last, performance.now() + delay + Math.random() * jitter);
    this.queue.push({ data, due: this.last });
    this.queued += data?.length ?? 0;
    if (!this.timer) this.pump();
  }

  pump() {
    clearTimeout(this.timer);
    this.timer = null;
    while (this.queue.length && !this.line.stalled) {
      const now = performance.now();
      const { data, due } = this.queue[0];
      const wait = Math.max(due, this.line.rate ? this.line.freeAt[this.way] : 0) - now;
      if (wait > 0) {
        this.timer = setTimeout(() => this.pump(), Math.ceil(wait));
        break;
      }
      this.queue.shift();
      this.queued -= data?.length ?? 0;
      if (this.to.destroyed) continue;
      if (data === null) this.to.end();
      else if (data === "abort") this.to.resetAndDestroy();
      else {
        // kbit/s is bits per millisecond. A late timer may catch up by 5 ms, a stall not at all.
        if (this.line.rate) this.line.freeAt[this.way] = Math.max(this.line.freeAt[this.way], now - 5) + (data.length * 8) / this.line.rate;
        this.to.write(data);
      }
    }
    this.more();
  }

  stop() {
    clearTimeout(this.timer);
    this.queue = [];
  }
}

export async function startLine({ to, listen = 0, delay = 0, jitter = 0, rate = 0, buffer = 1024, cutEvery = 0, stallAt, stallFor = 0, log = () => {} }) {
  const [host, port] = String(to).split(":");
  if (host !== LOOPBACK || !(Number(port) > 0)) throw new Error(`--to must be ${LOOPBACK}:<port>`);

  const connections = new Set();
  let stallTimer = null;
  const line = { delay, jitter, rate, buffer: buffer * 1024, stalled: false, freeAt: [0, 0] };
  const pipes = () => [...connections].flatMap((c) => c.pipes);

  const ok = () => {
    clearTimeout(stallTimer);
    line.stalled = false;
    line.freeAt = [0, 0];
    for (const pipe of pipes()) pipe.pump();
    log("ok");
  };
  const stall = (seconds = 0) => {
    clearTimeout(stallTimer);
    line.stalled = true;
    if (seconds > 0) stallTimer = setTimeout(ok, seconds * 1000);
    log(seconds > 0 ? `stalled for ${seconds} s` : "stalled until ok");
  };
  const cut = () => {
    log(`cut ${connections.size} connection(s)`);
    for (const { sockets } of connections) for (const socket of sockets) socket.resetAndDestroy();
  };

  const server = net.createServer({ allowHalfOpen: true, noDelay: true }, (near) => {
    const far = net.connect({ host, port: Number(port), allowHalfOpen: true, noDelay: true });
    const connection = { sockets: [near, far], pipes: [new Pipe(line, 0, near, far), new Pipe(line, 1, far, near)] };
    connections.add(connection);
    connection.sockets.forEach((socket, i) => {
      socket.on("error", () => {}); // "close" follows
      socket.on("close", (broken) => {
        if (connection.sockets.every((s) => s.destroyed)) {
          for (const pipe of connection.pipes) pipe.stop();
          connections.delete(connection);
        } else if (broken) {
          connection.pipes[i].add("abort");
        }
      });
    });
  });
  await new Promise((done, failed) => server.once("error", failed).listen(listen, LOOPBACK, done));

  const timers = [
    cutEvery > 0 && setInterval(cut, cutEvery * 1000),
    stallAt !== undefined && setTimeout(() => stall(stallFor), stallAt * 1000),
  ].filter(Boolean);

  return {
    port: server.address().port,
    stall, ok, cut,
    /** One line from stdin. False if it is not a command. */
    command(text) {
      const [word, value, ...rest] = text.trim().split(/\s+/);
      const number = value === undefined ? undefined : Number(value);
      if (rest.length || (number !== undefined && !(number >= 0))) return false;
      if (word === "stall") stall(number);
      else if (word === "cut" && number === undefined) cut();
      else if (word === "ok" && number === undefined) ok();
      else if (SETTINGS.includes(word) && number !== undefined) {
        line[word] = number;
        log(`${word} ${number}`);
      } else return false;
      return true;
    },
    close() {
      for (const timer of timers) clearTimeout(timer);
      clearTimeout(stallTimer);
      cut();
      return new Promise((done) => server.close(done));
    },
  };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const names = ["to", "listen", "delay", "jitter", "rate", "cut-every", "stall-at", "stall-for", "buffer", "name"];
  const { values } = parseArgs({ options: Object.fromEntries(names.map((n) => [n, { type: "string" }])) });
  const { to, name = "line", ...rest } = values;
  const numbers = Object.fromEntries(Object.entries(rest).map(([key, text]) => {
    const number = Number(text);
    if (!(number >= 0)) throw new Error(`--${key} needs a number, not "${text}"`);
    return [key.replace(/-(.)/g, (_, c) => c.toUpperCase()), number];
  }));
  const line = await startLine({ to, ...numbers, log: (text) => console.error(`${name}: ${text}`) });
  createInterface({ input: process.stdin }).on("line", (text) => {
    if (text.trim() && !line.command(text)) console.error(`${name}: not a command: ${text}`);
  });
  console.log(`listening 127.0.0.1:${line.port}`);
}
