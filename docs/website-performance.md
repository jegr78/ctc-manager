# Website performance

Lighthouse, the tool behind PageSpeed Insights, measures the public website on an emulated phone and on a desktop.

## What is measured

`lighthouse/pages.mjs` chooses the pages from a generated website: the main pages, the pages of the season with the most matchdays, and career pages of a team and a driver with little, middling and much content. Each is measured once per form factor.

Accessibility and SEO need 100 points, best practices 95. A page below that, or one that cannot be measured, fails the run and names the audit. Performance is only reported, because it depends on the machine.

## When it runs

| Run | Website |
|---|---|
| Pull request that changes the website or the tool | generated from the dev data of the change |
| After every publication, or by hand | the public website |

The check is not required for a merge. The table stands in the summary of the run, and its artifact holds the full reports.

## On your own machine

```bash
lighthouse/measure-dev.sh                 # start the app, generate the website, measure all pages
lighthouse/measure-dev.sh --only index    # only pages with this text in their address
node lighthouse/run.mjs --site docs/site --url https://jegr78.github.io/ctc-manager/
```

It needs Node and the Chromium of Playwright, or `LIGHTHOUSE_CHANNEL=chrome` for an installed Chrome. Reports go to `target/lighthouse`. Do not run other heavy work at the same time, it lowers the performance points.
