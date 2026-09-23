// Disposable upstream for the 18.01 HTTPS web-image smoke test only.
// It lets the test verify API and event proxy behavior without business data.
import { createServer } from "node:http";

createServer(async (request, response) => {
  if (request.url === "/api/v1/auth/me") {
    response.writeHead(401, { "Content-Type": "application/json; charset=utf-8" });
    response.end('{"code":"AUTH_REQUIRED","message":"يرجى تسجيل الدخول."}');
    return;
  }
  if (request.url === "/api/v1/events") {
    response.writeHead(200, { "Content-Type": "text/event-stream; charset=utf-8",
      "Cache-Control": "no-store" });
    response.write("event: ready\ndata: {\"highWater\":0}\n\n");
    setTimeout(() => response.end(), 200);
    return;
  }
  let receivedBytes = 0;
  for await (const chunk of request) receivedBytes += chunk.length;
  response.writeHead(200, { "Content-Type": "application/json; charset=utf-8" });
  response.end(JSON.stringify({ path: request.url, method: request.method,
    forwardedProto: request.headers["x-forwarded-proto"] ?? null, receivedBytes }));
}).listen(8080, "::");
