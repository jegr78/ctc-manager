import assert from "node:assert/strict";
import { mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import test from "node:test";
import { plan, problems, summaryMarkdown } from "./pages.mjs";

function website(files) {
  const site = mkdtempSync(join(tmpdir(), "site-"));
  for (const [path, size] of Object.entries(files)) {
    mkdirSync(dirname(join(site, path)), { recursive: true });
    writeFileSync(join(site, path), `<title>CTC - ${path}</title>${"x".repeat(size)}`);
  }
  return site;
}

const report = (scores, audits = {}) => ({
  categories: Object.fromEntries(Object.entries({ performance: 1, accessibility: 1, "best-practices": 1, seo: 1, ...scores })
    .map(([id, score]) => [id, { score, auditRefs: Object.keys(audits).map((audit) => ({ id: audit, weight: 1 })) }])),
  audits: Object.fromEntries(Object.entries(audits).map(([id, score]) => [id, { id, score }]))
});

test("the plan holds the main pages, the fullest season and small, middle and large details", () => {
  const site = website({ "index.html": 1, "teams.html": 1, "404.html": 1, "team/a.html": 5, "team/b.html": 1, "team/c.html": 3, "team/d.html": 9, "driver/x.html": 1,
    "season/one/standings.html": 1, "season/one/matchday/1.html": 1, "season/two/standings.html": 1, "season/two/matchday/1.html": 1, "season/two/matchday/2.html": 4 });

  const paths = plan(site).map((page) => page.path);

  assert.deepEqual(paths, ["index.html", "teams.html", "season/two/standings.html", "team/b.html", "team/a.html", "team/d.html", "driver/x.html",
    "season/two/matchday/2.html"]);
});

test("a folder without a website is refused", () => {
  assert.throws(() => plan(website({ "teams.html": 1 })), /no generated website/);
});

test("a low score names its audit, and a slow page fails nothing", () => {
  const results = [
    { path: "a.html", name: "A", formFactor: "mobile", report: report({ performance: 0.3 }) },
    { path: "b.html", name: "B", formFactor: "desktop", report: report({ seo: 0.91 }, { "meta-description": 0 }) },
    { path: "c.html", name: "C", formFactor: "mobile", failure: "no answer" }
  ];

  assert.deepEqual(problems(results), ["desktop b.html: seo is below 100 (meta-description)", "mobile c.html: no answer"]);
  assert.match(summaryMarkdown(results, "Test"), /\| B \| desktop \| 100 \| 100 \| 100 \| 91 \|.*meta-description \|/);
});
