// SPDX-License-Identifier: EPL-2.0
// Mutates the large isolated scene. Never run against a live gateway.
const fs = require("node:fs");
const assert = require("node:assert/strict");
const { chromium } = require("playwright");
const base = "https://127.0.0.1:19443";
const url = base + "/services/workspace/v1/";
const asset = "Asset-001-01";
const after = process.argv[2] === "--after-restart";
const out = process.env.BENCH_OUTPUT || ".";
async function verify(browser) {
  assert.equal(process.env.BENCH_SCENE, "isolated-large");
  const p = await browser.newPage({
    ignoreHTTPSErrors: true,
    viewport: { width: 1440, height: 950 },
  });
  const result = { mode: after ? "restart" : "edit", pageErrors: [] };
  const samples = [];
  let token = "";
  p.on("pageerror", (e) => result.pageErrors.push(e.name));
  p.on("request", (req) => {
    if (req.url().startsWith(url))
      token = req.headers()["x-xsrf-token"] || token;
    if (req.url().endsWith("/_read")) samples.push(req.postDataJSON().channels);
  });
  p.setDefaultTimeout(18000);
  const by = (s) => p.locator(s);
  const button = (name) => p.getByRole("button", { name, exact: true });
  const item = (pid) => by('[data-item="' + pid + '"]');
  const field = (id) => by('input[aria-label="' + id + '"]');
  const first = by('[data-channel="Point0001"]');
  const point = field("Point0001#register");
  const next = by('.detail [aria-label="下一页"]');
  const previous = by('.detail [aria-label="上一页"]');
  const headers = () => ({ "X-XSRF-Token": token });
  async function read(path) {
    const res = await p.request.get(url + path, { headers: headers() });
    assert.equal(res.status(), 200);
    return res.json();
  }
  async function submit(name, button) {
    const [res] = await Promise.all([
      p.waitForResponse(url + name),
      button.click(),
    ]);
    assert.equal(res.status(), 200, name + " submission failed");
    return res.request().postDataJSON();
  }
  async function conflict(name, data) {
    const res = await p.request.post(url + name, { data, headers: headers() });
    assert.equal(res.status(), 409);
    assert.equal((await res.json()).error, "CONFLICT");
    result[name + "StaleStatus"] = res.status();
  }
  try {
    result.anonymous = (await p.request.get(url + "directory")).status();
    assert.ok([401, 403].includes(result.anonymous));
    await p.goto(base + "/console/");
    await by("#login-user").fill("admin");
    await by("#login-password").fill(
      fs
        .readFileSync(process.env.BENCH_PASSWORD_FILE || "benchpass", "utf8")
        .trim(),
    );
    await button("登录").click();
    await by("[data-nav=drivers]").click();
    await item("PLC-001").waitFor();
    const d = await read("directory");
    assert.equal(d.items[0].factory, "bench.Sim");
    assert.equal(d.drivers, 80);
    assert.equal(d.assets, 320);
    assert.equal((await read("detail?pid=" + asset)).total, 400);
    assert.equal((await read("topology")).nodes.length, 320);
    const noToken = await p.request.post(url + "properties", { data: {} });
    result.noToken = noToken.status();
    assert.ok([401, 403].includes(result.noToken));
    await by('.browse [aria-label="下一页"]').click();
    await item("PLC-021").waitFor();
    const search = p.getByLabel("搜索驱动或 PID");
    await search.fill("PLC-080");
    await item("PLC-080").waitFor();
    await search.fill("");
    await item("PLC-001").click();
    await field("station").waitFor();
    if (!after) {
      assert.equal(await field("station").inputValue(), "1");
      await field("station").fill("4321");
      const patch = await submit("properties", button("保存 · 1"));
      await p.waitForFunction(
        () =>
          document.querySelector('[aria-label="station"]')?.value === "4321" &&
          document.querySelector("[data-form-dirty=false]"),
      );
      await conflict("properties", patch);
    }
    result.station = await field("station").inputValue();
    assert.equal(result.station, "4321");
    await item(asset).click();
    await first.waitFor();
    assert.equal(await by("[data-channel]").count(), 20);
    if (!after) {
      await button("实时读取").click();
      await p.waitForFunction(() =>
        document
          .querySelector('[data-live-value="Point0001"]')
          ?.textContent.includes("rpm"),
      );
      await p.screenshot({ path: out + "/live.png" });
      await next.click();
      await p.waitForFunction(() =>
        document
          .querySelector('[data-live-value="Point0021"]')
          ?.textContent.includes("rpm"),
      );
      await button("停止读取").click();
      assert.equal(samples.length, 2);
      for (const [page, names] of samples.entries()) {
        assert.deepEqual(
          names,
          Array.from(
            { length: 20 },
            (_, i) => "Point" + String(page * 20 + i + 1).padStart(4, "0"),
          ),
        );
      }
      result.samplePages = samples.map((names) => [
        names[0],
        names.at(-1),
        names.length,
      ]);
      await previous.click();
      await first.locator("button").click();
      await point.fill("245");
      await next.click();
      await by('[data-channel="Point0021"]').waitFor();
      await p.waitForTimeout(550);
      assert.equal(await by('[data-channel="Point0021"]').count(), 1);
      await previous.click();
      await point.waitFor();
      assert.equal(await point.inputValue(), "245");
      result.draftAcrossPages = true;
      await submit("properties", button("保存 · 1"));
      await p.waitForFunction(
        () =>
          document.querySelector('[aria-label="Point0001#register"]')?.value ===
            "245" && document.querySelector("[data-form-dirty=false]"),
      );
      assert.equal(samples.length, 2);
    } else await first.locator("button").click();
    result.register = await point.inputValue();
    assert.equal(result.register, "245");
    await p.getByLabel("搜索通道").fill("0400");
    await by('[data-channel="Point0400"]').waitFor();
    assert.equal(await by("[data-channel]").count(), 1);
    await by("[data-nav=wires]").click();
    await by("[data-graph-ready]").waitFor();
    if (!after) {
      await by(".nodetable button").first().click();
      await first.waitFor();
      const box = await by("canvas").boundingBox();
      const x = box.x + box.width / 2,
        y = box.y + box.height / 2;
      await p.mouse.move(x, y);
      await p.mouse.down();
      await p.mouse.move(x + 23, y + 21, { steps: 6 });
      await p.mouse.up();
      await by("summary").filter({ hasText: "关联连线" }).click();
      await p.getByLabel("目标节点").selectOption("Asset-002-01");
      await button("添加连线").click();
      await p.screenshot({ path: out + "/graph-edit.png" });
      const change = await submit("layout", button("保存画布"));
      await by('[data-graph-ready="320-241"]').waitFor();
      await conflict("layout", change);
    }
    const graph = await read("topology");
    const node = graph.nodes.find((n) => n.pid === asset);
    result.graph = [graph.nodes.length, graph.edges.length, node.x, node.y];
    assert.deepEqual(result.graph, [320, 241, 63, 71]);
    assert.ok(
      graph.edges.some(
        (e) => e.emitter === asset && e.receiver === "Asset-002-01",
      ),
    );
    await button("退出").click();
    await by("#login-user").waitFor();
    result.afterLogout = (
      await p.request.get(url + "directory", { headers: headers() })
    ).status();
    assert.ok([401, 403].includes(result.afterLogout));
    assert.deepEqual(result.pageErrors, []);
    result.ok = true;
  } catch (e) {
    console.error(e.message.slice(0, 320));
    await p.screenshot({ path: out + "/verify-error.png" }).catch(() => {});
    process.exitCode = 1;
  } finally {
    console.log(JSON.stringify(result));
  }
}
(async () => {
  const browser = await chromium.launch({ channel: "chrome" });
  try {
    await verify(browser);
  } finally {
    await browser.close();
  }
})().catch((e) => {
  console.error(e.message);
  process.exitCode = 1;
});
