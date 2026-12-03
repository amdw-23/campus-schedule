// Functions above are generated from the existing desktop parser.
function isVisible(element) {
  for (let node = element; node; node = node.parentElement) {
    if (isHidden(node)) return false;
  }
  return true;
}

const input = document.getElementById("file");
const status = document.getElementById("status");
const result = document.getElementById("result");
const preview = document.getElementById("preview");
let reading = 0;
let current = null;

input.addEventListener("change", async () => {
  const request = ++reading;
  result.hidden = true;
  preview.value = "";
  current = null;
  document.getElementById("courses").replaceChildren();
  document.getElementById("fallback").open = false;
  status.textContent = "";
  const file = input.files[0];
  if (!file) return;
  status.textContent = "正在读取课表文件…";
  try {
    if (file.size > 2 * 1024 * 1024) throw new Error("HTML 文件超过 2 MiB。");
    const text = new TextDecoder("utf-8", {fatal:true}).decode(await file.arrayBuffer());
    if (request !== reading) return;
    // The chosen HTML stays inside an inert template. It is never attached to the page.
    const template = document.createElement("template");
    template.innerHTML = text;
    const tables = Array.from(template.content.querySelectorAll("table#timetable")).filter(isVisible);
    if (tables.length !== 1) throw new Error("需要一张完整的课表。请打开课表所在页面或框架后再保存 HTML。");
    const parsed = parseTable(tables[0]);
    if (!parsed.courses.length) throw new Error("此文件中没有可导出的课程。");
    const semester = readSemester(template.content);
    current = {
      schemaVersion: 1,
      source: "hohai-academic-timetable-dom",
      exportTime: new Date().toISOString(),
      semester,
      statistics: parsed.statistics,
      diagnostics: parsed.diagnostics,
      courses: parsed.courses.map(item => item.record),
    };
    preview.value = JSON.stringify(current, null, 2) + "\n";
    const list = document.getElementById("courses");
    for (const course of current.courses) {
      const item = document.createElement("li");
      item.textContent = [
        course.courseName,
        "星期" + "一二三四五六日"[course.weekday - 1] + " · 节次 " + course.periods.join("、"),
        "周次 " + (course.teachingWeeks.join("、") || "待核对"),
        "教学楼 " + (course.building || "待核对"),
        "教室 " + (course.classroom || "待核对"),
      ].join("\n");
      list.append(item);
    }
    result.hidden = false;
    status.textContent = `识别到 ${current.courses.length} 条课程 · ${semester || "学期待确认"}`;
  } catch (error) {
    if (request === reading) status.textContent = error instanceof TypeError ?
      "读取失败。请选择 UTF-8 编码的课表 HTML 文件。" : error.message;
  }
});

document.getElementById("select").addEventListener("click", () => {
  preview.focus();
  preview.select();
});

document.getElementById("save").addEventListener("click", () => {
  if (!current) return;
  let url;
  try {
    url = URL.createObjectURL(new Blob([preview.value], {type:"application/json;charset=utf-8"}));
    const link = document.createElement("a");
    link.href = url;
    link.download = `CampusSchedule-Hohai-${current.semester || "term-unknown"}.json`;
    link.click();
    status.textContent = "已请求下载，请在下载目录确认。没有文件可展开下方保存说明。";
  } catch {
    document.getElementById("fallback").open = true;
    status.textContent = "无法启动下载，可在预览框复制完整 JSON。";
  } finally {
    if (url) setTimeout(() => URL.revokeObjectURL(url), 30000);
  }
});
