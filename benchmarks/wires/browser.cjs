// SPDX-License-Identifier: EPL-2.0
// Run with the Playwright installation used by the management center.
const fs = require("node:fs");
const { chromium } = require("playwright");
const [variant, scene, rounds = "6", output = "."] = process.argv.slice(2);
const base = process.env.BENCH_ORIGIN || "https://127.0.0.1:19443";
const password = fs
  .readFileSync(process.env.BENCH_PASSWORD_FILE || "benchpass", "utf8")
  .trim();
const react = variant === "react";
const nodes = scene === "large" ? 320 : 64;
const links = nodes * 0.75;
async function trial(browser, n) {
  const context = await browser.newContext({
    ignoreHTTPSErrors: true,
    viewport: { width: 1440, height: 950 },
    locale: "en-US",
  });
  const page = await context.newPage();
  page.setDefaultTimeout(45000);
  const errors = [];
  page.on("pageerror", (e) => errors.push(e.name));
  await page.addInitScript(() => {
    window.tasks = [];
    new PerformanceObserver((list) => {
      for (const e of list.getEntries())
        window.tasks.push([e.startTime, e.duration]);
    }).observe({ type: "longtask" });
  });
  const result = { variant, scene, n, chrome: browser.version(), errors };
  const text = (s) => page.getByText(s, { exact: true }).first();
  try {
    await page.goto(base + (react ? "/console/" : "/admin/auth"));
    await page.locator("#login-user").fill("admin");
    await page.locator("#login-password").fill(password);
    await page
      .getByRole("button", { name: react ? "登录" : "Login", exact: true })
      .click();
    const nav = react
      ? page.locator("[data-nav=drivers]")
      : text("Drivers and Assets");
    await nav.waitFor({ state: "visible" });
    if (!react) await text("Device Info").waitFor();
    await page.waitForTimeout(600);
    async function measure(key, trigger, ready) {
      await trigger.waitFor({ state: "visible" });
      await trigger.scrollIntoViewIfNeeded();
      // Measure in the page. Playwright locator retries have their own backoff and
      // must not be included in the timing. Allow two frames after readiness.
      await page.evaluate(
        ({ key, react, nodes, links }) => {
          window.tasks = [];
          performance.clearResourceTimings();
          const visible = () => {
            const has = (selector) =>
              !!document.querySelector(selector)?.getClientRects().length;
            if (key === "directory")
              return react
                ? has('[data-item="PLC-001"]')
                : document.querySelectorAll("tr[__gwt_row]").length >= 400;
            if (key === "driver")
              return react
                ? has('[data-detail="PLC-001"]') &&
                    has('[data-item="Asset-001-01"]')
                : document.body.textContent.includes("Driver - PLC-001");
            if (key === "asset")
              return react
                ? has('[data-channel="Point0001"]')
                : has("tr[__gwt_row] input[type=checkbox]");
            if (react)
              return has('[data-graph-ready="' + nodes + "-" + links + '"]');
            return (
              (document.querySelectorAll("g.element").length === nodes &&
                document.querySelectorAll("g.link").length === links) ||
              /OPERATION_NOT_SUPPORTED|ILLEGAL_ARGUMENT|CONFIGURATION_CONFLICT|INTERNAL_ERROR/.test(
                document.body.textContent,
              )
            );
          };
          window.painted = new Promise((resolve) => {
            document.addEventListener(
              "click",
              () => {
                window.start = performance.now();
                const check = () => {
                  if (visible())
                    requestAnimationFrame(() =>
                      requestAnimationFrame(() => resolve(performance.now())),
                    );
                  else if (performance.now() - window.start < 45000)
                    requestAnimationFrame(check);
                  else resolve(-1);
                };
                requestAnimationFrame(check);
              },
              { capture: true, once: true },
            );
          });
        },
        { key, react, nodes, links },
      );
      await trigger.click();
      await ready();
      const metrics = await page.evaluate(async () => {
        const end = await window.painted;
        if (end < window.start) throw Error("render readiness timed out");
        const t = end - window.start;
        const resources = performance
          .getEntriesByType("resource")
          .filter(
            (e) =>
              e.startTime >= window.start &&
              e.startTime <= end &&
              ["fetch", "xmlhttprequest"].includes(e.initiatorType),
          );
        return {
          ms: Math.round(t),
          requests: resources.length,
          bodyBytes: resources.reduce((a, e) => a + e.decodedBodySize, 0),
          transferBytes: resources.reduce((a, e) => a + e.transferSize, 0),
          maxTask: Math.max(
            0,
            ...window.tasks
              .filter(([s]) => s >= window.start - 2 && s <= end)
              .map(([, d]) => Math.round(d)),
          ),
          dom: document.querySelectorAll("*").length,
        };
      });
      result[key] = metrics;
      await page.waitForTimeout(220);
      if (n === 1)
        await page.screenshot({
          path: output + "/" + scene + "-" + variant + "-" + key + ".png",
        });
    }
    const driver = react
      ? page.locator('[data-item="PLC-001"]')
      : text("PLC-001");
    await measure("directory", nav, () => driver.waitFor({ state: "visible" }));
    const asset = react
      ? page.locator('[data-item="Asset-001-01"]')
      : text("-> Asset-001-01");
    await measure("driver", driver, async () => {
      await asset.waitFor({ state: "visible" });
      await (
        react
          ? page.locator('[data-detail="PLC-001"]')
          : text("Driver - PLC-001")
      ).waitFor({ state: "visible" });
    });
    await measure("asset", asset, async () => {
      await (
        react
          ? page.locator('[data-channel="Point0001"]')
          : page.locator("tr[__gwt_row] input[type=checkbox]").first()
      ).waitFor({ state: "visible" });
    });
    await measure(
      "wires",
      react ? page.locator("[data-nav=wires]") : text("Wire Graph"),
      async () => {
        await page.waitForFunction(
          ({ nodes, links, react }) =>
            react
              ? document.querySelector(
                  '[data-graph-ready="' + nodes + "-" + links + '"]',
                )
              : (document.querySelectorAll("g.element").length === nodes &&
                  document.querySelectorAll("g.link").length === links) ||
                /OPERATION_NOT_SUPPORTED|ILLEGAL_ARGUMENT|CONFIGURATION_CONFLICT|INTERNAL_ERROR/.test(
                  document.body.innerText,
                ),
          { nodes, links, react },
        );
      },
    );
    result.graph = await page.evaluate(
      (react) =>
        react
          ? document.querySelector("[data-graph-ready]").dataset.graphReady
          : document.body.innerText.match(
              /OPERATION_NOT_SUPPORTED|ILLEGAL_ARGUMENT|CONFIGURATION_CONFLICT|INTERNAL_ERROR/,
            )?.[0] ||
            document.querySelectorAll("g.element").length +
              "-" +
              document.querySelectorAll("g.link").length,
      react,
    );
    if (result.graph !== nodes + "-" + links) {
      result.failure = result.wires;
      delete result.wires;
    }
  } catch (e) {
    result.testError = String(e).slice(0, 230);
    await page
      .screenshot({ path: output + "/" + scene + "-" + variant + "-error.png" })
      .catch(() => {});
    console.error((await page.locator("body").innerText()).slice(-280));
    process.exitCode = 1;
  } finally {
    await context.close();
  }
  return result;
}
(async () => {
  const browser = await chromium.launch({ channel: "chrome" });
  try {
    for (let n = 0; n < Number(rounds); n++) {
      const row = await trial(browser, n);
      console.log(JSON.stringify(row));
      if (row.testError) break;
    }
  } finally {
    await browser.close();
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
