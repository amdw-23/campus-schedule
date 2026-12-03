"use strict";
const {test, before, after} = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const {pathToFileURL} = require("node:url");
const {chromium} = require(process.env.CAMPUS_PLAYWRIGHT_CORE || "playwright-core");

const fixtures = path.join(__dirname, "../app/src/test/resources/fixtures");
const example = fs.readFileSync(path.join(fixtures, "hohai-synthetic.html"), "utf8");
const expected = JSON.parse(fs.readFileSync(path.join(fixtures, "hohai-synthetic.json"), "utf8"));
let browser;
before(async () => {
  const systemEdge = "C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe";
  browser = await chromium.launch({executablePath: process.env.CAMPUS_BROWSER_PATH ||
    (fs.existsSync(systemEdge) ? systemEdge : undefined)});
  console.log("Browser:", browser.version());
});
after(async () => { if (browser) await browser.close(); });

async function open(t, width = 360) {
  const context = await browser.newContext({viewport:{width, height:800}});
  t.after(() => context.close());
  const outbound = [];
  await context.route(/^https?:/, route => {
    outbound.push(route.request().url());
    return route.abort();
  });
  const page = await context.newPage();
  await page.goto(pathToFileURL(path.join(__dirname, "offline.html")).href);
  return {page, outbound};
}

function choose(page, input) {
  return page.getByLabel("课表 HTML 文件").setInputFiles({
    name:"fixture.html", mimeType:"text/html", buffer:Buffer.from(input)
  });
}

test("offline file opens in a narrow viewport and downloads the full Android fixture", async t => {
  const {page, outbound} = await open(t, 320);
  await choose(page, example);
  await page.getByRole("status").getByText(/识别到 7 条/).waitFor();
  const area = page.getByLabel("JSON 预览");
  await page.locator("summary").click();
  assert(await area.isVisible());
  assert(await area.evaluate(node => node.getBoundingClientRect().right <= innerWidth));
  const blob = page.waitForEvent("download");
  await page.getByRole("button", {name:"下载 JSON"}).click();
  const download = await blob;
  const {exportTime, ...data} = JSON.parse(fs.readFileSync(await download.path(), "utf8"));
  assert.equal(new Date(exportTime).toISOString(), exportTime);
  assert.deepEqual(data, expected);
  assert.deepEqual(outbound, []);
});

test("untrusted page markup remains inert and does not request resources", async t => {
  const {page, outbound} = await open(t);
  await choose(page, example + '<img src="https://fixture.invalid/img"><iframe src="https://fixture.invalid/frame"></iframe>' +
    "<script>document.body.dataset.fixtureRan = 'yes';</script>");
  await page.getByRole("status").getByText(/识别到 7 条/).waitFor();
  assert.equal(await page.locator("body").getAttribute("data-fixture-ran"), null);
  assert.equal(await page.locator("iframe, img").count(), 0);
  assert.deepEqual(outbound, []);
});

test("selecting a malformed, ambiguous or oversized file clears the old download", async t => {
  const {page} = await open(t);
  await choose(page, example);
  await page.getByRole("status").getByText(/识别到 7 条/).waitFor();
  const table = example.match(/<table[\s\S]*?<\/table>/)[0];
  for (const [markup, message] of [
    ["<p>未保存课表</p>", /需要一张完整/],
    [example + table, /需要一张完整/],
    [example.replace("星期三", "错误表头"), /星期表头/],
    [Buffer.from([0xC3, 0x28]), /UTF-8/],
    ["x".repeat(2 * 1024 * 1024 + 1), /超过 2 MiB/],
  ]) {
    await choose(page, markup);
    await page.getByRole("status").getByText(message).waitFor();
    assert(!await page.getByRole("button",{name:"下载 JSON"}).isVisible());
  }
});

for (const width of [320, 360]) {
  test("course details and download fallback at " + width + "px", async t => {
    const {page} = await open(t, width);
    await page.getByLabel("课表 HTML 文件").setInputFiles(path.join(fixtures, "hohai-synthetic.html"));
    await page.getByText(/识别到 7 条/).waitFor();
    const rows = await page.locator("#courses li").allTextContents();
    assert.equal(rows.length, expected.courses.length);
    expected.courses.forEach((course, i) => {
      const lines = rows[i].split("\n");
      assert.equal(lines[2], "周次 " + (course.teachingWeeks.join("、") || "待核对"));
      assert.equal(lines[3], "教学楼 " + (course.building || "待核对"));
      assert.equal(lines[4], "教室 " + (course.classroom || "待核对"));
    });
    assert(rows.find(row => row.startsWith("河流地貌\n")).includes("周次 3、4、6、7、8\n"));
    assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
    await page.evaluate(() => { URL.createObjectURL = () => { throw new Error("download unavailable"); }; });
    await page.getByRole("button", {name:"下载 JSON"}).click();
    await page.getByRole("button", {name:"全选 JSON"}).click();
    const selected = await page.locator("#preview").evaluate(el => el.value.slice(el.selectionStart, el.selectionEnd));
    const {exportTime, ...data} = JSON.parse(selected);
    assert.deepEqual(data, expected);
  });
}
