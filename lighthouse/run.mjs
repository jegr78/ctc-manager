import { createServer } from "node:http";
import { createReadStream, mkdirSync, mkdtempSync, rmSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { extname, join, normalize, resolve, sep } from "node:path";
import { parseArgs } from "node:util";
import { createGzip } from "node:zlib";
import lighthouse from "lighthouse";
import desktopConfig from "lighthouse/core/config/desktop-config.js";
import { chromium } from "playwright-core";
import { FORM_FACTORS, plan, problems, summaryMarkdown } from "./pages.mjs";

const { values } = parseArgs({ options: {
  site: { type: "string" }, url: { type: "string" }, output: { type: "string", default: "target/lighthouse" }, only: { type: "string" }, port: { type: "string", default: "9444" }
} });
if (!values.site) throw new Error("Usage: node lighthouse/run.mjs --site FOLDER [--url PUBLIC_ADDRESS] [--output FOLDER] [--only TEXT] [--port NUMBER]");

const TYPES = { ".html": "text/html; charset=utf-8", ".css": "text/css", ".js": "text/javascript", ".json": "application/json", ".png": "image/png",
  ".jpg": "image/jpeg", ".webp": "image/webp", ".avif": "image/avif", ".svg": "image/svg+xml", ".woff2": "font/woff2", ".ttf": "font/ttf" };
const site = resolve(values.site);

function listen(target, number) {
  return new Promise((started, failed) => target.once("error", failed).listen(number, "127.0.0.1", started));
}

/** Serves the folder compressed and with the cache time of GitHub Pages. */
const server = createServer((request, response) => {
  const file = join(site, normalize(decodeURIComponent(new URL(request.url, "http://localhost").pathname)));
  let found = false;
  try {
    found = file.startsWith(site + sep) && statSync(file).isFile();
  } catch {
    found = false;
  }
  if (!found) {
    response.writeHead(404).end();
    return;
  }
  const type = TYPES[extname(file).toLowerCase()] ?? "application/octet-stream";
  const text = /text|json|svg|javascript|ttf/.test(type);
  response.writeHead(200, { "Content-Type": type, "Cache-Control": "max-age=600", ...(text ? { "Content-Encoding": "gzip" } : {}) });
  if (text) createReadStream(file).pipe(createGzip()).pipe(response);
  else createReadStream(file).pipe(response);
});
if (!values.url) await listen(server, Number(values.port));
const origin = values.url ? values.url.replace(/\/*$/, "/") : `http://127.0.0.1:${values.port}/`;

const debugging = createServer();
await listen(debugging, 0);
const { port } = debugging.address();
await new Promise((closed) => debugging.close(closed));
const profile = mkdtempSync(join(tmpdir(), "lighthouse-"));
const context = await chromium.launchPersistentContext(profile, {
  headless: true, channel: process.env.LIGHTHOUSE_CHANNEL ?? "chromium", args: [`--remote-debugging-port=${port}`]
});
mkdirSync(join(values.output, "reports"), { recursive: true });
const results = [];
const chosen = plan(site).filter((page) => !values.only || page.path.includes(values.only));
for (const formFactor of FORM_FACTORS) {
  for (const page of chosen) {
    const summary = { ...page, formFactor };
    try {
      const result = await lighthouse(origin + page.path, { port, output: ["html", "json"], logLevel: "error" },
        formFactor === "desktop" ? desktopConfig : undefined);
      if (result.lhr.runtimeError) throw new Error(result.lhr.runtimeError.message);
      const file = join(values.output, "reports", `${formFactor}-${page.path.replaceAll("/", "-").replace(/\.html$/, "")}`);
      writeFileSync(`${file}.html`, result.report[0]);
      writeFileSync(`${file}.json`, result.report[1]);
      summary.report = result.lhr;
    } catch (error) {
      summary.failure = error.message.replace(/[\s|]+/g, " ").trim();
    }
    process.stdout.write(`${formFactor} ${page.path} ${summary.failure ?? "measured"}\n`);
    results.push(summary);
  }
}
await context.close();
rmSync(profile, { recursive: true, force: true });
server.close();
writeFileSync(join(values.output, "summary.md"), summaryMarkdown(results, values.url ? `Public website ${origin}` : `Generated website in ${values.site}`));
const found = problems(results);
found.forEach((problem) => process.stderr.write(`${problem}\n`));
if (results.length === 0 || found.length > 0) process.exitCode = 1;
