import { createServer, request as backendRequest } from "node:https";
import { readFile } from "node:fs/promises";
import { resolve, extname } from "node:path";
import { fileURLToPath } from "node:url";

const dist = resolve(fileURLToPath(new URL("../../../frontend/dist/", import.meta.url)));

/** Local HTTPS static frontend plus same-origin proxy to the disposable Spring backend. */
export async function startRealServiceOrigin() {
  if (!process.env.ROWAD_REAL_AUTH_ORIGIN || !process.env.ROWAD_REAL_AUTH_PFX) {
    throw new Error("Disposable HTTPS backend configuration is missing");
  }
  const backend = new URL(process.env.ROWAD_REAL_AUTH_ORIGIN);
  const pfx = await readFile(process.env.ROWAD_REAL_AUTH_PFX);
  const eventStreams = new Set();
  let eventStreamsPaused = false;
  let backendApiPaused = false;
  const server = createServer({ pfx, passphrase: "disposable-https-test-only" }, async (req, res) => {
    try {
      const path = new URL(req.url, "https://127.0.0.1").pathname;
      if (path.startsWith("/api/")) {
        if (backendApiPaused) {
          res.writeHead(503).end();
          return;
        }
        if (path === "/api/v1/events" && eventStreamsPaused) {
          res.writeHead(503).end();
          return;
        }
        const proxied = backendRequest({ protocol: backend.protocol, hostname: backend.hostname,
          port: backend.port, path: req.url, method: req.method, headers: req.headers,
          rejectUnauthorized: false }, (upstream) => {
          res.writeHead(upstream.statusCode, upstream.headers);
          upstream.pipe(res);
        });
        // A closed browser tab must close the upstream SSE socket too. Otherwise
        // test contexts leave live backend streams behind until a later heartbeat.
        if (path === "/api/v1/events") eventStreams.add(res);
        res.on("close", () => {
          eventStreams.delete(res);
          proxied.destroy();
        });
        proxied.on("error", () => {
          if (!res.destroyed && !res.headersSent) res.writeHead(502).end();
          else if (!res.destroyed) res.destroy();
        });
        req.pipe(proxied);
        return;
      }
      const file = path.startsWith("/assets/") ? resolve(dist, `.${path}`) : resolve(dist, "index.html");
      if (!file.startsWith(dist + "\\") && file !== resolve(dist, "index.html")) {
        res.writeHead(404).end(); return;
      }
      const type = extname(file) === ".js" ? "text/javascript"
        : extname(file) === ".css" ? "text/css"
          : extname(file) === ".svg" ? "image/svg+xml"
            : extname(file) === ".ttf" ? "font/ttf" : "text/html";
      const content = await readFile(file);
      res.writeHead(200, { "content-type": `${type}; charset=utf-8` });
      res.end(content);
    } catch {
      if (!res.destroyed && !res.headersSent) res.writeHead(404).end();
      else if (!res.destroyed) res.destroy();
    }
  });
  await new Promise((done) => server.listen(0, "127.0.0.1", done));
  return {
    origin: `https://127.0.0.1:${server.address().port}`,
    pauseEventStreams: () => {
      eventStreamsPaused = true;
      for (const response of eventStreams) response.destroy();
    },
    resumeEventStreams: () => { eventStreamsPaused = false; },
    pauseBackendApi: () => {
      backendApiPaused = true;
      for (const response of eventStreams) response.destroy();
    },
    resumeBackendApi: () => { backendApiPaused = false; },
    close: () => new Promise((done, reject) =>
      server.close((error) => error ? reject(error) : done())),
  };
}
