// ==UserScript==
// @name         Campus Schedule · 河海大学课表提取
// @namespace    campus-schedule.local
// @version      0.6.0
// @description  手动读取当前课表，预览后在本地保存 JSON
// @match        https://jwxt.hhu.edu.cn/jsxsd/*
// @run-at       context-menu
// @noframes
// @sandbox      DOM
// @grant        none
// @downloadURL  none
// @updateURL    none
// ==/UserScript==

(() => {
  "use strict";

  const origin = "https://jwxt.hhu.edu.cn";
  const panelId = "campus-schedule-hohai-extractor";
  const weekdays = [..."一二三四五六日"].map(day => "星期" + day);
  const bands = [..."一二三四五"].map(band => "第" + band + "大节");
  const fieldsByTitle = new Map([
    ["教师", "teacher"], ["周次(节次)", "rawWeekText"], ["教学楼", "building"], ["教室", "classroom"]
  ]);
  const ignored = "style,script,noscript,template,input,img,.item-box";
  const divider = /^[-‐–—－]{5,}$/u;
  const weekTypes = new Map([
    ["每周", "ALL"], ["全周", "ALL"], ["单", "ODD"], ["单周", "ODD"], ["双", "EVEN"], ["双周", "EVEN"]
  ]);
  const sequence = (start, end) => Array.from({ length: end - start + 1 }, (_, offset) => start + offset);

  function normalizeTiming(text) {
    return text.normalize("NFKC").replace(/[、]/gu, ",").replace(/[–—−]/gu, "-")
      .replace(/【/gu, "[").replace(/】/gu, "]").replace(/\s+/gu, "");
  }

  function parseWeeks(text) {
    const parts = text.split(",").map(item =>
      /^(\d{1,2})(?:-(\d{1,2}))?(?:\((周|每周|全周|单周?|双周?)\)|(周|每周|全周|单周?|双周?))?$/u.exec(item)
    );
    if (parts.some(part => !part)) throw new Error("INVALID_WEEK_SYNTAX");
    const labels = parts.map(part => part[3] || part[4]);
    if (labels.at(-1) && !labels.slice(0, -1).some(Boolean)) labels.fill(labels.at(-1));

    const weeks = new Set();
    const weekRanges = parts.map((part, index) => {
      const startWeek = Number(part[1]);
      const endWeek = Number(part[2] || part[1]);
      if (startWeek < 1 || endWeek < startWeek || endWeek > 26) {
        throw new Error("WEEK_OUT_OF_RANGE_OR_REVERSED");
      }
      const weekType = weekTypes.get(labels[index]) || "UNKNOWN";
      const actual = sequence(startWeek, endWeek).filter(week =>
        weekType === "ODD" ? week % 2 === 1 : weekType === "EVEN" ? week % 2 === 0 : true
      );
      if (!actual.length) throw new Error("WEEK_PARITY_EMPTY");
      actual.forEach(week => weeks.add(week));
      return { startWeek, endWeek, weekType };
    });
    const types = new Set(weekRanges.map(range => range.weekType));
    return { teachingWeeks: [...weeks].sort((a, b) => a - b), weekRanges, types };
  }

  function parseTiming(raw, issues, notices) {
    const timing = { teachingWeeks: [], weekRanges: [], weekType: "UNKNOWN", periods: [] };
    if (!raw) {
      issues.push("MISSING_WEEK_AND_SECTIONS");
      return timing;
    }

    const normalized = normalizeTiming(raw);
    const bracket = normalized.indexOf("[");
    try {
      const { teachingWeeks, weekRanges, types } =
        parseWeeks(bracket < 0 ? normalized : normalized.slice(0, bracket));
      Object.assign(timing, { teachingWeeks, weekRanges, weekType: types.size === 1 ? [...types][0] : "UNKNOWN" });
      if (types.has("UNKNOWN")) notices.push("NO_EXPLICIT_WEEK_PARITY");
      if (types.size > 1) notices.push("MIXED_WEEK_RULES");
    } catch (error) {
      issues.push(error.message);
    }

    const match = bracket >= 0 && /^\[(\d{1,2}(?:[-,]\d{1,2})*)节\]$/u.exec(normalized.slice(bracket));
    if (!match) {
      issues.push("INVALID_OR_MISSING_SECTIONS");
      return timing;
    }
    const numbers = match[1].split(/[-,]/u).map(Number);
    if (numbers.some((n, i) => n < 1 || n > 24 || (i > 0 && n <= numbers[i - 1]))) {
      issues.push("SECTION_OUT_OF_RANGE_OR_REVERSED");
      return timing;
    }
    timing.periods = numbers.length === 2 && match[1].includes("-")
      ? sequence(numbers[0], numbers[1]) : numbers;
    if (timing.periods.some((period, i) => period !== timing.periods[0] + i)) {
      issues.push("DISJOINT_SECTIONS");
    }
    return timing;
  }

  function isHidden(element) {
    const { display, visibility } = element.style;
    return element.hasAttribute("hidden") || display === "none" || visibility === "hidden";
  }

  // Read only text nodes. Rich tooltip markup and image URLs are deliberately ignored.
  function fieldText(element) {
    let value = "";
    for (const child of element.childNodes) {
      if (child.nodeType === 3) value += child.nodeValue;
      if (child.nodeType === 1 && !child.matches(ignored)) value += fieldText(child);
    }
    return value;
  }

  function* fieldTokens(container) {
    for (const child of container.childNodes) {
      if (child.nodeType === 3) {
        const value = child.nodeValue.trim();
        if (value) yield [divider.test(value) ? "separator" : "courseName", value];
      } else if (child.nodeType === 1 && !child.matches(ignored)) {
        if (child.tagName === "HR") {
          yield ["separator", ""];
        } else if (child.hasAttribute("title")) {
          const key = fieldsByTitle.get(child.getAttribute("title").normalize("NFKC").trim());
          if (key) yield [key, fieldText(child).trim()];
        } else if (!isHidden(child)) {
          if (child.tagName === "FONT") {
            if (child.hasAttribute("name")) continue;
            const value = fieldText(child).trim();
            if (value) yield [divider.test(value) ? "separator" : "courseName", value];
          } else if (!child.matches("br,.kbcontent,.kbcontent1")) {
            yield* fieldTokens(child);
          }
        }
      }
    }
  }

  function groups(container) {
    const result = [];
    let values = new Map(), ambiguous = new Set(), raw = [];
    for (const [key, value] of fieldTokens(container)) {
      if (key === "separator" || (key === "courseName" && values.has(key) && values.size > 1)) {
        if (values.size) result.push({ values, ambiguous, raw });
        values = new Map();
        ambiguous = new Set();
        raw = [];
      }
      if (key === "separator") continue;
      if (value) raw.push(value);
      if (!values.has(key)) {
        values.set(key, value || null);
      } else if (key === "courseName") {
        values.set(key, values.get(key) + value);
      } else if (values.get(key) !== value) {
        ambiguous.add(key);
        values.set(key, null);
      }
    }
    if (values.size) result.push({ values, ambiguous, raw });
    return result;
  }

  function makeCourse(block, weekday, band, ordinal) {
    const { values, ambiguous, raw } = block;
    const issues = [], notices = [];
    const rawWeekText = values.get("rawWeekText") ?? null;
    const timing = parseTiming(rawWeekText, issues, notices);
    for (const key of [...ambiguous].sort()) issues.push("AMBIGUOUS_" + key);
    const required = [
      ["courseName", "MISSING_COURSE_NAME"], ["teacher", "MISSING_TEACHER"],
      ["building", "MISSING_BUILDING"], ["classroom", "MISSING_CLASSROOM"]
    ];
    for (const [key, code] of required) if (!values.get(key)) issues.push(code);
    const record = {
      courseName: values.get("courseName") ?? null,
      teacher: values.get("teacher") ?? null,
      building: values.get("building") ?? null,
      classroom: values.get("classroom") ?? null,
      weekday,
      startPeriod: timing.periods[0] ?? null,
      endPeriod: timing.periods.at(-1) ?? null,
      periods: timing.periods,
      teachingWeeks: timing.teachingWeeks,
      weekType: timing.weekType,
      weekRanges: timing.weekRanges,
      rawWeekText,
      rawText: raw.join("\n"),
      warnings: [...issues, ...notices]
    };
    return { record, issues, band, ordinal, localNode: [weekday, band, ordinal].join("-") };
  }

  function tableRows(table) {
    let days = null;
    const rows = [];
    let remarkRows = 0;
    for (const row of table.rows) {
      const cells = [...row.cells];
      if (!cells.length) continue;
      const labels = cells.map(cell => cell.tagName === "TH" ? fieldText(cell).trim() : "");
      const dayHeaders = labels.filter((text, i) => cells[i].tagName === "TH" && weekdays.includes(text));
      if (dayHeaders.includes("星期一") || dayHeaders.length >= 2) {
        const mapped = labels.slice(1).map(label => weekdays.indexOf(label) + 1);
        if (days || cells.length !== 8 || new Set(mapped).size !== 7 || mapped.includes(0) ||
            cells.slice(1).some(cell => cell.tagName !== "TH" || cell.rowSpan !== 1 || cell.colSpan !== 1)) {
          throw new Error("星期表头与已验证模板不匹配。");
        }
        days = mapped;
      } else {
        const first = cells[0].tagName === "TH" ? labels[0] : "";
        const band = bands.indexOf(first) + 1;
        if (band) {
          if (!days || cells.length !== 8 || cells.slice(1).some(cell => cell.tagName !== "TD") ||
              cells.some(cell => cell.colSpan !== 1 || cell.rowSpan !== 1)) {
            throw new Error("课表格局与已验证模板不同，无法可靠确定星期。");
          }
          rows.push({ band, cells: cells.slice(1).map((cell, index) => [days[index], cell]) });
        } else if (/^备注[:：]?$/u.test(first)) {
          remarkRows++;
        } else if (!(cells.length === 1 && cells[0].colSpan === 8)) {
          throw new Error("发现未知课表行，请核对是否打开了学期理论课表。");
        }
      }
    }
    if (!days || rows.length !== 5 || new Set(rows.map(row => row.band)).size !== 5) {
      throw new Error("需要完整的星期表头和五个大节。");
    }
    return { rows, remarkRows };
  }

  function readCell(cell, weekday, band, statistics, diagnostics) {
    const nodes = [...cell.querySelectorAll(".kbcontent,.kbcontent1")]
      .filter(node => !node.parentElement.closest(".kbcontent,.kbcontent1"));
    const full = [];
    let simplified = 0;
    const flag = code => diagnostics.push({ code, weekday, majorSection: band });

    for (const node of nodes) {
      const blocks = groups(node);
      if (node.classList.contains("kbcontent1")) {
        simplified += blocks.length;
      } else if (blocks.length) {
        if (isHidden(node)) flag("HIDDEN_FULL_CONTAINER_REVIEW");
        else full.push(...blocks);
      }
    }
    statistics.excludedSimplifiedBlocks += simplified;
    if (simplified && !full.length) flag("SIMPLIFIED_ONLY_CELL_REVIEW");
    if (full.length > 1) statistics.multiCourseCells++;
    if (!full.length && !simplified) statistics.emptyCourseCells++;
    if (!nodes.length && [...cell.childNodes].some(child => child.nodeType === 3
      ? /\S/u.test(child.nodeValue) : child.nodeType === 1 && !child.matches(ignored + ",br") && !isHidden(child))) {
      flag("UNRECOGNIZED_COURSE_CELL");
    }
    return full.map((block, index) => makeCourse(block, weekday, band, index + 1));
  }

  function excludeMirrors(courses, statistics, diagnostics) {
    const seen = new Map();
    return courses.filter(({ record, issues, band }) => {
      if (issues.length) return true;
      const key = JSON.stringify([
        record.courseName, record.weekday, record.periods, record.teachingWeeks, record.weekType,
        record.weekRanges, record.teacher, record.building, record.classroom
      ]);
      const oldBand = seen.get(key);
      if (oldBand === undefined) {
        seen.set(key, band);
        return true;
      }
      const mirror = oldBand !== band;
      diagnostics.push({
        code: mirror ? "CROSS_BAND_EXACT_MIRROR" : "SAME_BAND_IDENTICAL_REVIEW",
        weekday: record.weekday, majorSection: band
      });
      if (mirror) statistics.excludedCrossBandMirrors++;
      return !mirror;
    });
  }

  function parseTable(table) {
    const { rows, remarkRows } = tableRows(table);
    const statistics = {
      excludedRemarkRows: remarkRows, excludedSimplifiedBlocks: 0, excludedCrossBandMirrors: 0,
      emptyCourseCells: 0, multiCourseCells: 0
    };
    const diagnostics = [];
    const blocks = rows.flatMap(({ band, cells }) =>
      cells.flatMap(([day, cell]) => readCell(cell, day, band, statistics, diagnostics))
    );
    const courses = excludeMirrors(blocks, statistics, diagnostics);
    courses.sort((a, b) => a.record.weekday - b.record.weekday ||
      (a.record.startPeriod ?? 999) - (b.record.startPeriod ?? 999) || a.band - b.band || a.ordinal - b.ordinal);
    Object.assign(statistics, {
      candidateBlocks: blocks.length,
      recognizedCourses: courses.length,
      completeCourses: courses.filter(item => !item.issues.length).length,
      missingLocation: courses.filter(({ record }) => !record.building || !record.classroom).length,
      missingWeeks: courses.filter(({ record }) => !record.teachingWeeks.length).length,
      unrecognizedItems: diagnostics.filter(item =>
        ["HIDDEN_FULL_CONTAINER_REVIEW", "SIMPLIFIED_ONLY_CELL_REVIEW", "UNRECOGNIZED_COURSE_CELL"].includes(item.code)
      ).length
    });
    return { courses, diagnostics, statistics };
  }

  function isSchoolPage(doc) {
    try {
      const url = new URL(doc.URL);
      return url.origin === origin && url.pathname.startsWith("/jsxsd/") &&
        !/(?:^|\/)(?:sso|login|caslogin)[^/]*$/iu.test(url.pathname);
    } catch {
      return false;
    }
  }

  function isVisible(element) {
    if (!element.getClientRects().length) return false;
    const { visibility, opacity } = element.ownerDocument.defaultView.getComputedStyle(element);
    return visibility === "visible" && opacity !== "0";
  }

  function findTimetable(doc, depth = 0) {
    if (depth > 5 || !isSchoolPage(doc)) return [];
    const tables = [...doc.querySelectorAll("table#timetable")].filter(isVisible);
    for (const frame of doc.querySelectorAll("iframe,frame")) {
      if (!isVisible(frame)) continue;
      // contentDocument is null for a cross-origin frame.
      const nested = frame.contentDocument;
      if (nested) tables.push(...findTimetable(nested, depth + 1));
    }
    return tables;
  }

  function readSemester(doc) {
    const choices = new Set();
    const selectors = "select#xnxq,select#xnxq01id,select#xnxqdm,select[name=xnxq],select[name=xnxq01id],select[name=xnxqdm]";
    const term = /^(\d{4})\s*[-—－/]\s*(\d{4})\s*(?:学年)?\s*(?:[-—－/]\s*|第\s*)?([12一二])\s*(?:学期)?$/u;
    for (const select of doc.querySelectorAll(selectors)) {
      if (!isVisible(select)) continue;
      const label = select.selectedOptions[0]?.textContent?.trim() ?? "";
      const match = term.exec(label);
      if (match && Number(match[2]) === Number(match[1]) + 1) {
        const number = { 一: "1", 二: "2" }[match[3]] || match[3];
        choices.add([match[1], match[2], number].join("-"));
      }
    }
    return choices.size === 1 ? [...choices][0] : null;
  }

  const styles = `
dialog { color:#17283e; background:#f8fbff; border:1px solid #aabbd1; border-radius:16px;
 width:min(720px, calc(100vw - 32px)); max-height:min(85vh, 860px); overflow:auto;
 padding:20px; box-sizing:border-box; font:15px/1.5 system-ui,sans-serif; }
dialog::backdrop { background:rgb(17 32 61 / 58%); }
h2 { margin:0 0 12px; font-size:21px; }
p,ul { margin:8px 0; }
summary { cursor:pointer; font-weight:650; overflow-wrap:anywhere; }
details { padding:10px; margin-block:6px; background:white; border:1px solid #dbe6f4; border-radius:8px; }
.details { white-space:pre-wrap; overflow-wrap:anywhere; background:#eff4fa; padding:8px; }
.warn { color:#8f4215; }
.bar { display:flex; flex-wrap:wrap; gap:8px; margin-block:12px 0; }
button { font:inherit; min-height:40px; cursor:pointer; border:1px solid #849cbc; border-radius:8px; padding:6px 12px; }
button:focus-visible,input:focus-visible,summary:focus-visible { outline:2px solid #1555b0; outline-offset:2px; }
button.primary { color:white; background:#175bb4; border-color:#175bb4; }
button:disabled { opacity:.55; cursor:default; }
label { display:block; margin-block:12px; }
`;

  const warningLabels = new Map(Object.entries({
    MISSING_WEEK_AND_SECTIONS: "缺少周次和节次",
    INVALID_WEEK_SYNTAX: "周次格式无法识别",
    WEEK_OUT_OF_RANGE_OR_REVERSED: "周次超出 1–26 周或起止颠倒",
    WEEK_PARITY_EMPTY: "单双周规则未匹配到实际周",
    INVALID_OR_MISSING_SECTIONS: "节次缺失或格式无法识别",
    SECTION_OUT_OF_RANGE_OR_REVERSED: "节次超出 1–24 节或顺序异常",
    DISJOINT_SECTIONS: "节次不连续，请核对实际节次集合",
    NO_EXPLICIT_WEEK_PARITY: "未明确标注单双周，已保留列出的周次",
    MIXED_WEEK_RULES: "各周段规则不同，详见各周段",
    MISSING_COURSE_NAME: "缺少课程名称",
    MISSING_TEACHER: "缺少教师",
    MISSING_BUILDING: "缺少教学楼",
    MISSING_CLASSROOM: "缺少教室",
    AMBIGUOUS_teacher: "出现不一致的教师字段",
    AMBIGUOUS_building: "出现不一致的教学楼字段",
    AMBIGUOUS_classroom: "出现不一致的教室字段",
    AMBIGUOUS_rawWeekText: "出现不一致的周次节次字段",
    HIDDEN_FULL_CONTAINER_REVIEW: "存在带课程数据的隐藏完整容器，请核对",
    SIMPLIFIED_ONLY_CELL_REVIEW: "单元格只有简版数据，请核对",
    UNRECOGNIZED_COURSE_CELL: "有内容但找不到已验证的课程容器",
    CROSS_BAND_EXACT_MIRROR: "已排除跨大节重复显示的同一安排",
    SAME_BAND_IDENTICAL_REVIEW: "同一大节存在相同安排，已保留并提示"
  }));

  function element(tag, text, className) {
    const node = document.createElement(tag);
    if (text !== undefined) node.textContent = text;
    if (className) node.className = className;
    return node;
  }

  function courseDetails({ record, localNode }) {
    const block = element("details");
    const periods = record.periods.length ? "第 " + record.periods.join("、") + " 节" : "节次待核对";
    const weeks = record.teachingWeeks.length ? record.teachingWeeks.join("、") + " 周" : "待核对";
    block.append(element("summary", weekdays[record.weekday - 1] + " · " + periods +
      " · " + (record.courseName || "课程名称待核对") + (record.warnings.length ? " · 有提示" : "")));
    const type = { ALL: "每周", ODD: "单周", EVEN: "双周", UNKNOWN: "待核对" }[record.weekType];
    block.append(
      element("p", "教师：" + (record.teacher || "待核对")),
      element("p", "教学楼：" + (record.building || "待核对") + "　教室：" + (record.classroom || "待核对")),
      element("p", "教学周：" + weeks + "　单双周：" + type),
      element("p", "核对位置（星期–大节–顺序）：" + localNode)
    );
    if (record.warnings.length) {
      const list = element("ul", undefined, "warn");
      for (const warning of record.warnings) list.append(element("li", warningLabels.get(warning) || warning));
      block.append(list);
    }
    const raw = element("details");
    raw.append(element("summary", "查看原始课程文字"), element("p", record.rawText || "无", "details"));
    block.append(raw);
    return block;
  }

  function saveJson(target, parsed, semester) {
    const now = new Date();
    const data = {
      schemaVersion: 1,
      source: "hohai-academic-timetable-dom",
      exportTime: now.toISOString(),
      semester,
      statistics: parsed.statistics,
      diagnostics: parsed.diagnostics,
      courses: parsed.courses.map(item => item.record)
    };
    const file = new Blob([JSON.stringify(data, null, 2) + "\n"], { type: "application/json;charset=utf-8" });
    const url = URL.createObjectURL(file);
    const link = element("a");
    link.href = url;
    link.download = "CampusSchedule-Hohai-" + (semester || "term-unknown") + "-" +
      now.toISOString().slice(0, 10) + ".json";
    try {
      target.append(link);
      link.click();
    } finally {
      link.remove();
      setTimeout(() => URL.revokeObjectURL(url), 30_000);
    }
  }

  function showPanel() {
    document.getElementById(panelId)?.remove();
    const host = element("div");
    host.id = panelId;
    const shadow = host.attachShadow({ mode: "open" });
    if (typeof CSSStyleSheet === "function" && CSSStyleSheet.prototype.replaceSync &&
        "adoptedStyleSheets" in shadow) {
      const sheet = new CSSStyleSheet();
      sheet.replaceSync(styles);
      shadow.adoptedStyleSheets = [sheet];
    } else {
      shadow.append(element("style", styles));
    }
    const dialog = element("dialog");
    const title = element("h2", "河海大学课表提取");
    title.id = "campus-title";
    dialog.setAttribute("aria-labelledby", title.id);
    const contents = element("div");
    const controls = element("div", undefined, "bar");
    const reparse = element("button", "重新解析");
    const save = element("button", "导出 JSON", "primary");
    const close = element("button", "关闭");
    const confirmation = element("label");
    const checkbox = element("input");
    checkbox.type = "checkbox";
    confirmation.append(checkbox, " 我已核对预览，确认在此设备保存 JSON");
    const notice = element("p");
    notice.setAttribute("role", "status");
    controls.append(reparse, save, close);
    dialog.append(title, contents, confirmation, controls, notice);
    shadow.append(dialog);
    document.documentElement.append(host);
    let snapshot = null;

    function refresh() {
      contents.replaceChildren();
      notice.textContent = "";
      checkbox.checked = false;
      snapshot = null;
      save.disabled = true;
      confirmation.hidden = true;
      try {
        const tables = findTimetable(document);
        if (!tables.length) throw new Error("当前没有可读取的课表。请打开「我的课表 → 学期理论课表」，等待表格显示后重试。");
        if (tables.length !== 1) throw new Error("发现多张可见课表。请关闭其他课表页签后重试。");
        const [table] = tables;
        const parsed = parseTable(table);
        const semester = readSemester(table.ownerDocument);
        const stats = parsed.statistics;
        contents.append(
          element("p", "识别到 " + stats.recognizedCourses + " 条 · 字段齐全 " + stats.completeCourses +
            " 条 · 缺失地点 " + stats.missingLocation + " 条 · 缺失周次 " + stats.missingWeeks +
            " 条 · 未识别项 " + stats.unrecognizedItems + " 个"),
          element("p", "学期：" + (semester || "待确认"))
        );
        if (parsed.diagnostics.length) {
          const details = element("details");
          const list = element("ul");
          for (const item of parsed.diagnostics) {
            list.append(element("li", weekdays[item.weekday - 1] + " · " + bands[item.majorSection - 1] +
              " · " + (warningLabels.get(item.code) || item.code)));
          }
          details.append(element("summary", "查看课表结构提示（" + parsed.diagnostics.length + " 项）"), list);
          contents.append(details);
        }
        for (const item of parsed.courses) contents.append(courseDetails(item));
        if (parsed.courses.length) {
          snapshot = { parsed, semester };
          confirmation.hidden = false;
        } else {
          contents.append(element("p", "当前没有可导出的课程。", "warn"));
        }
      } catch (error) {
        contents.append(element("p", error.message, "warn"));
      }
    }

    reparse.addEventListener("click", event => { if (event.isTrusted) refresh(); });
    checkbox.addEventListener("change", event => { if (event.isTrusted) save.disabled = !snapshot || !checkbox.checked; });
    save.addEventListener("click", event => {
      if (!event.isTrusted || !checkbox.checked || !snapshot) return;
      try {
        saveJson(shadow, snapshot.parsed, snapshot.semester);
      } catch {
        notice.textContent = "无法启动 JSON 下载。请在当前浏览器允许下载后重试。";
        return;
      }
      checkbox.checked = false;
      save.disabled = true;
      notice.textContent = "已请求下载，可在浏览器下载记录中查看。";
    });
    close.addEventListener("click", () => dialog.close());
    dialog.addEventListener("close", () => host.remove());
    refresh();
    dialog.showModal();
  }

  if (isSchoolPage(document) && window === window.top) showPanel();
})();

