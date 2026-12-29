import { readdirSync, readFileSync, statSync } from "node:fs";
import { join } from "node:path";

const MAIN = ["index", "calendar", "signup", "teams", "drivers", "alltime-standings", "alltime-driver-ranking", "statistics", "archive", "links"];
const SEASON = ["standings", "matchdays", "driver-ranking", "playoff", "statistics", "incidents", "info"];
export const FORM_FACTORS = ["mobile", "desktop"];

/** The smallest, the middle and the largest page of a folder, because little and much content load differently. */
function sample(site, folder) {
  const files = pages(site, folder).sort((a, b) => a.size - b.size || a.path.localeCompare(b.path));
  return [...new Set([0, Math.floor(files.length / 2), files.length - 1].map((index) => files[index]?.path).filter(Boolean))];
}

function pages(site, folder) {
  try {
    return readdirSync(join(site, folder)).filter((name) => name.endsWith(".html"))
      .map((name) => ({ path: `${folder}/${name}`, size: statSync(join(site, folder, name)).size }));
  } catch {
    return [];
  }
}

/** The season with the most matchdays stands for all of them. */
function fullestSeason(site) {
  let seasons = [];
  try {
    seasons = readdirSync(join(site, "season"));
  } catch {
    return undefined;
  }
  return seasons.map((id) => ({ id, days: pages(site, `season/${id}/matchday`).length }))
    .sort((a, b) => b.days - a.days || a.id.localeCompare(b.id))[0]?.id;
}

export function plan(site) {
  const exists = (path) => {
    try {
      return statSync(join(site, path)).isFile();
    } catch {
      return false;
    }
  };
  const main = MAIN.map((name) => `${name}.html`).filter(exists);
  if (!main.includes("index.html")) throw new Error(`${site} holds no generated website`);
  const season = fullestSeason(site);
  const ofSeason = season ? SEASON.map((name) => `season/${season}/${name}.html`).filter(exists) : [];
  const details = [...sample(site, "team"), ...sample(site, "driver")];
  if (season) for (const folder of ["matchday", "team", "driver"]) details.push(...sample(site, `season/${season}/${folder}`).slice(-1));
  return [...main, ...ofSeason, ...details].map((path) => ({ path, name: nameOf(site, path) }));
}

function nameOf(site, path) {
  const title = /<title>([^<]*)<\/title>/.exec(readFileSync(join(site, path), "utf8"))?.[1] ?? path;
  return title.replace(/^CTC - /, "").replaceAll("&amp;", "&").replaceAll("|", "/");
}

const SCORES = ["performance", "accessibility", "best-practices", "seo"];
const METRICS = [["first-contentful-paint", (value) => `${(value / 1000).toFixed(1)} s`], ["largest-contentful-paint", (value) => `${(value / 1000).toFixed(1)} s`],
  ["total-blocking-time", (value) => `${Math.round(value)} ms`], ["cumulative-layout-shift", (value) => value.toFixed(3)]];

export function failedAudits(report, category) {
  const counted = new Set((category ? [category] : SCORES).flatMap((id) => report.categories[id]?.auditRefs.filter((ref) => ref.weight > 0).map((ref) => ref.id) ?? []));
  return Object.values(report.audits).filter((audit) => counted.has(audit.id) && typeof audit.score === "number" && audit.score < 0.9).map((audit) => audit.id);
}

const REQUIRED = [["accessibility", 100], ["seo", 100], ["best-practices", 95]];

/** Scores that do not depend on the speed of the machine have a limit; performance is only reported. */
export function problems(results) {
  return results.flatMap(({ path, formFactor, report, failure }) => failure ? [`${formFactor} ${path}: ${failure}`]
    : REQUIRED.filter(([id, limit]) => Math.round((report.categories[id]?.score ?? 0) * 100) < limit)
      .map(([id, limit]) => `${formFactor} ${path}: ${id} is below ${limit} (${failedAudits(report, id).join(", ")})`));
}

export function summaryMarkdown(results, source) {
  const rows = results.map(({ name, formFactor, report, failure }) => {
    if (failure) return `| ${name} | ${formFactor} | failed: ${failure} |`;
    const scores = SCORES.map((id) => Math.round((report.categories[id]?.score ?? 0) * 100));
    const metrics = METRICS.map(([id, format]) => format(report.audits[id]?.numericValue ?? 0));
    return `| ${[name, formFactor, ...scores, ...metrics, failedAudits(report).join(", ")].join(" | ")} |`;
  });
  return ["## Lighthouse", "", `${source}. Accessibility and SEO need 100, best practices 95. Performance is only reported.`, "",
    "| Page | Form factor | Performance | Accessibility | Best practices | SEO | FCP | LCP | TBT | CLS | Below 90 |",
    "|---|---|---|---|---|---|---|---|---|---|---|", ...rows, ""].join("\n");
}
