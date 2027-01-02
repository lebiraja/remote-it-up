/*
 * SPDX-FileCopyrightText: 2027 Lebi
 *
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
// The real relay code (away/relay/src) in Cloudflare's local engine, on 127.0.0.1 only. Lab only.
//   node relay.mjs [--port 8787]      prints "listening 127.0.0.1:<port>"
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";
import { parseArgs } from "node:util";

// The tools are those of away/relay: `npm ci --ignore-scripts` there.
const need = createRequire(new URL("../relay/package.json", import.meta.url));

export async function startRelay({ port = 0 } = {}) {
  const { build } = need("esbuild");
  const { Miniflare } = need("miniflare");
  const bundle = await build({
    entryPoints: [fileURLToPath(new URL("relay/worker.ts", import.meta.url))],
    bundle: true, format: "esm", target: "es2024", external: ["cloudflare:workers"], write: false, logLevel: "warning",
  });
  const mf = new Miniflare({
    host: "127.0.0.1",
    port,
    cf: false, // or it would ask the internet for an example request
    workers: [{
      config: {
        name: "lab-only",
        compatibilityDate: "2026-12-01",
        manifest: { mainModule: "index.js", modulesRoot: "/", modules: { "index.js": { type: "esm", contents: bundle.outputFiles[0].text } } },
        env: { LINK: { type: "durable-object", worker: "lab-only", exportName: "Link" } },
        exports: { Link: { type: "durable-object", storage: "sqlite" } },
      },
    }],
  });
  const url = await mf.ready;
  return { port: Number(url.port), dispose: () => mf.dispose() };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const { values } = parseArgs({ options: { port: { type: "string", default: "0" } } });
  const relay = await startRelay({ port: Number(values.port) });
  let leaving = false;
  const leave = () => {
    if (leaving) return;
    leaving = true;
    setTimeout(() => process.exit(1), 5000).unref();
    relay.dispose().finally(() => process.exit(0));
  };
  for (const signal of ["SIGINT", "SIGTERM", "SIGHUP"]) process.on(signal, leave);
  console.log(`listening 127.0.0.1:${relay.port}`);
}
