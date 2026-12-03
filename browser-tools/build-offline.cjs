"use strict";
const fs = require("node:fs");
const path = require("node:path");
const {createHash} = require("node:crypto");

const sourcePath = process.env.CAMPUS_DESKTOP_SCRIPT || path.join(__dirname,
  "desktop-extractor/campus-schedule-hohai.user.js");
const source = fs.readFileSync(sourcePath, "utf8").replace(/\r\n/g, "\n");
const start = source.indexOf("  const weekdays");
const end = source.indexOf("  function isSchoolPage", start);
const termStart = source.indexOf("  function readSemester");
const termEnd = source.indexOf("  const styles", termStart);
if (start < 0 || end < 0 || termStart < 0 || termEnd < 0) throw new Error("Desktop parser boundaries changed");

const read = name => fs.readFileSync(path.join(__dirname, name), "utf8").replace(/\r\n/g, "\n");
const digest = createHash("sha256").update(source).digest("hex");
const code = `"use strict";
// Generated from campus-schedule-hohai.user.js. Upstream normalized SHA-256: ${digest}
(() => {
${source.slice(start, end)}
${source.slice(termStart, termEnd)}
${read("offline.js")}
})();
`;
if (/<\/script/i.test(code)) throw new Error("Unexpected closing script tag in generated code");
const scriptHash = createHash("sha256").update(code).digest("base64");
const page = read("offline.template.html").replace("{{CSP_HASH}}", () => scriptHash).replace("{{CODE}}", () => code);
fs.writeFileSync(path.join(__dirname, "offline.html"), page);
