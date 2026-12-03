package com.example.campusschedule.importing

import java.io.File
import java.time.DayOfWeek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class BrowserJsonTimetableReaderTest {
    @Test
    fun matchesAllNineteenRowsOfTheRealBrowserExport() {
        val sample = System.getenv("CAMPUS_BROWSER_JSON_SAMPLE")
        val reference = System.getenv("CAMPUS_BROWSER_JSON_EXPECTED_TSV")
        assumeTrue("Supply the real export and its historical TSV for this regression.", sample != null || reference != null)
        val timetable = File(requireNotNull(sample)).inputStream().use(BrowserJsonTimetableReader::read)
        val expected = File(requireNotNull(reference)).readLines().map { it.split('\t') }

        assertEquals(1, timetable.schemaVersion)
        assertEquals("2026-2027-1", timetable.semester)
        assertEquals("hohai-academic-timetable-dom", timetable.source)
        assertNull(timetable.school)
        assertEquals(19, timetable.statistics?.get("recognizedCourses"))
        assertEquals(19, timetable.rows.size)
        assertEquals(19, expected.size)
        assertTrue(timetable.rows.all { it.canImport })

        val actual = timetable.rows.zip(expected).map { (row, columns) ->
            val course = requireNotNull(row.course)
            assertEquals(emptyList<BrowserJsonIssue>(), row.issues)
            assertEquals(columns[3], course.courseName)
            assertEquals(columns[1].toInt(), course.weekday?.value)
            assertEquals(columns[4].toInt(), course.startPeriod)
            assertEquals(columns[5].toInt(), course.endPeriod)
            assertEquals((columns[4].toInt()..columns[5].toInt()).toList(), course.periods)
            assertEquals(columns[6].split(',').map(String::toInt), course.teachingWeeks)
            assertEquals(BrowserJsonWeekType.UNKNOWN, course.weekType)
            assertEquals(columns[8], course.teacher)
            assertEquals(columns[9], course.building)
            assertEquals(columns[10], course.classroom)
            assertEquals(columns[12], course.rawWeekText)
            assertEquals(listOf("NO_EXPLICIT_WEEK_PARITY"), course.warnings)
            for (field in listOf(3, 8, 9, 10, 12)) {
                assertTrue(requireNotNull(course.rawText).contains(columns[field]))
            }
            val segments = columns[13].split(',').map {
                val (start, end, type) = it.split('-', ':')
                BrowserJsonWeekRange(start.toInt(), end.toInt(), BrowserJsonWeekType.valueOf(type))
            }
            assertTrue(segments.all { it.weekType == BrowserJsonWeekType.UNKNOWN })
            assertEquals(segments, course.weekRanges)
            assertEquals(course.teachingWeeks, segments.flatMap {
                (requireNotNull(it.startWeek)..requireNotNull(it.endWeek)).toList()
            }.distinct().sorted())
            course
        }
        val nonContinuous = actual.map { it.teachingWeeks }.filter { it.last() - it.first() + 1 != it.size }
        assertEquals(listOf(listOf(3, 4, 6, 7, 8), listOf(1, 2, 3, 4, 6), listOf(4, 7, 8, 9)),
            nonContinuous)
    }

    @Test
    fun sortsAndDeduplicatesWeeksWithoutInventingMissingWeeks() {
        val row = readRows(VALID.replace("[3,4,6,7,8]", "[8,3,7,4,6,3]")).single()
        assertTrue(row.canImport)
        val course = requireNotNull(row.course)
        assertEquals(listOf(3, 4, 6, 7, 8), course.teachingWeeks)
        assertEquals(BrowserJsonWeekType.UNKNOWN, course.weekType)
        assertEquals(listOf(BrowserJsonWeekType.UNKNOWN, BrowserJsonWeekType.UNKNOWN),
            course.weekRanges.map { it.weekType })
        assertEquals(listOf("NO_EXPLICIT_WEEK_PARITY", "FUTURE_WARNING"), course.warnings)
        assertEquals("模拟课\n3-4,6-8(周)[1-2节]", course.rawText)
    }

    @Test
    fun preservesMixedAndExplicitParity() {
        val mixed = VALID.replace("[3,4,6,7,8]", "[1,3,6,8]")
            .replace("""{"startWeek":3,"endWeek":4,"weekType":"UNKNOWN"}""",
                """{"startWeek":1,"endWeek":4,"weekType":"ODD"}""")
            .replace("""{"startWeek":6,"endWeek":8,"weekType":"UNKNOWN"}""",
                """{"startWeek":6,"endWeek":8,"weekType":"EVEN"}""")
        val valid = readRows(mixed).single()
        assertTrue(valid.canImport)
        assertEquals(BrowserJsonWeekType.UNKNOWN, valid.course?.weekType)
        assertEquals(listOf(BrowserJsonWeekType.ODD, BrowserJsonWeekType.EVEN),
            valid.course?.weekRanges?.map { it.weekType })
        val invalid = readRows(mixed.replaceFirst(""""weekType":"UNKNOWN"""", """"weekType":"ALL"""")).single()
        assertFalse(invalid.canImport)
        assertTrue(invalid.issues.any { it.field == "weekType" })
    }

    @Test
    fun marksTheIncorrectRowAndContinuesParsingLaterRows() {
        val missingName = VALID.replace(""""courseName":"模拟课",""", "")
        val rows = readRows(VALID, "false", missingName, VALID)
        assertEquals(listOf(0, 1, 2, 3), rows.map { it.index })
        assertEquals(listOf(true, false, false, true), rows.map { it.canImport })
        assertNull(rows[1].course)
        assertEquals("course", rows[1].issues.single().field)
        assertEquals("courseName", rows[2].issues.single().field)
        assertNull(rows[2].course?.courseName)
    }

    @Test
    fun retainsLocationsIndependentlyAndReadsDocumentMetadata() {
        val missingBuilding = VALID.replace(""""building":"北教"""", """"building":null""")
        val missingClassroom = VALID.replace(""""classroom":"北教北教303",""", "")
        val parsed = read("""{"schemaVersion":1,"semester":null,"school":"河海大学","source":"test","statistics":{"recognizedCourses":2},"courses":[$missingBuilding,$missingClassroom]}""")
        assertNull(parsed.semester)
        assertEquals("河海大学", parsed.school)
        assertEquals("test", parsed.source)
        assertEquals(mapOf("recognizedCourses" to 2), parsed.statistics)
        assertTrue(parsed.rows.all { it.canImport })
        assertNull(parsed.rows[0].course?.building)
        assertEquals("北教北教303", parsed.rows[0].course?.classroom)
        assertEquals("北教", parsed.rows[1].course?.building)
        assertNull(parsed.rows[1].course?.classroom)
    }

    @Test
    fun rejectsInconsistentWeekSetsWithoutChangingTheSuppliedSet() {
        val row = readRows(VALID.replace("[3,4,6,7,8]", "[3,4,5,6,7,8]")).single()
        assertFalse(row.canImport)
        assertEquals("teachingWeeks", row.issues.single().field)
        assertEquals(listOf(3, 4, 5, 6, 7, 8), row.course?.teachingWeeks)
    }

    @Test
    fun flagsDisjointPeriodsAndEndpointMismatches() {
        val disjoint = VALID.replace(""""endPeriod":2,""", """"endPeriod":3,""")
            .replace("[1,2]", "[1,3]")
        val mismatched = VALID.replace(""""endPeriod":2,""", """"endPeriod":3,""")
        val rows = readRows(disjoint, mismatched)
        assertTrue(rows.none { it.canImport })
        assertTrue(rows[0].issues.single().message.contains("不连续"))
        assertEquals(listOf(1, 3), rows[0].course?.periods)
        assertTrue(rows[1].issues.single().message.contains("不一致"))
    }

    @Test
    fun flagsOutOfRangeValuesAndMissingScheduleFields() {
        val outOfBounds = VALID.replace(""""weekday":2,""", """"weekday":8,""")
            .replace(""""endPeriod":2,""", """"endPeriod":25,""")
            .replace("[3,4,6,7,8]", "[3,4,6,7,27]")
            .replace(""""endWeek":8,""", """"endWeek":27,""")
        val missing = VALID.replace(""""periods":[1,2],""", "")
            .replace(""""teachingWeeks":[3,4,6,7,8],""", "")
        val rows = readRows(outOfBounds, missing, VALID)
        val invalid = rows[0]
        assertFalse(invalid.canImport)
        assertTrue(invalid.issues.map { it.field }.containsAll(
            listOf("weekday", "endPeriod", "teachingWeeks[4]", "weekRanges[1].endWeek")))
        assertFalse(rows[1].canImport)
        assertTrue(rows[1].issues.map { it.field }.containsAll(listOf("periods", "teachingWeeks")))
        assertTrue(rows[2].canImport)
        assertEquals(DayOfWeek.TUESDAY, rows[2].course?.weekday)
    }

    @Test
    fun rejectsAWeekRangeThatCannotProduceAnyActiveWeeks() {
        val source = VALID.replace("""{"startWeek":3,"endWeek":4,"weekType":"UNKNOWN"}""",
            """{"startWeek":4,"endWeek":4,"weekType":"ODD"}""")
            .replace("[3,4,6,7,8]", "[6,7,8]")
        val row = readRows(source).single()
        assertFalse(row.canImport)
        assertEquals("weekRanges[0]", row.issues.single().field)
    }

    @Test
    fun rejectsUnsupportedSchemaVersionAndMalformedDocuments() {
        val error = assertThrows(BrowserJsonReadException::class.java) {
            read("""{"schemaVersion":2,"courses":[]}""")
        }
        assertTrue(requireNotNull(error.message).contains("不支持 schemaVersion 2"))
        listOf(
            """{"schemaVersion":"1","courses":[]}""",
            """{"schemaVersion":1,"courses":{}}""",
            """{"schemaVersion":1,"courses":[]} {}""",
            """{"schemaVersion":1,"courses":[}""",
        ).forEach { document ->
            assertThrows(BrowserJsonReadException::class.java) { read(document) }
        }
    }

    @Test
    fun distinguishesInvalidEncodingFromIncompleteJsonAndHandlesBom() {
        val utf8Error = assertThrows(BrowserJsonReadException::class.java) {
            BrowserJsonTimetableReader.read(byteArrayOf(0xC3.toByte(), 0x28).inputStream())
        }
        assertTrue(requireNotNull(utf8Error.message).contains("UTF-8"))
        val incomplete = assertThrows(BrowserJsonReadException::class.java) {
            read("""{"schemaVersion":1,"courses":[""")
        }
        assertTrue(requireNotNull(incomplete.message).contains("完整内容"))
        assertTrue(read("\uFEFF" + """{"schemaVersion":1,"courses":[$VALID]}""").rows.single().canImport)
    }

    @Test
    fun rejectsOversizedOrIncompleteExports() {
        val tooLarge = assertThrows(BrowserJsonReadException::class.java) {
            BrowserJsonTimetableReader.read(ByteArray(BrowserJsonTimetableReader.MAX_FILE_BYTES + 1).inputStream())
        }
        assertTrue(requireNotNull(tooLarge.message).contains("2 MiB"))
        val atLimit = readRows(*Array(MAX_IMPORT_ROWS) { VALID })
        assertEquals(MAX_IMPORT_ROWS, atLimit.size)
        val tooMany = assertThrows(BrowserJsonReadException::class.java) {
            readRows(*Array(MAX_IMPORT_ROWS + 1) { VALID })
        }
        assertTrue(requireNotNull(tooMany.message).contains("$MAX_IMPORT_ROWS"))
        val missing = assertThrows(BrowserJsonReadException::class.java) {
            read("""{"schemaVersion":1,"statistics":{"recognizedCourses":2},"courses":[$VALID]}""")
        }
        assertTrue(requireNotNull(missing.message).contains("实际有 1 条"))
    }

    private fun readRows(vararg sources: String) =
        read("""{"schemaVersion":1,"courses":[${sources.joinToString(",")}]}""").rows

    private fun read(text: String) = BrowserJsonTimetableReader.read(text.byteInputStream())

    private companion object {
        val VALID = """{
            "courseName":"模拟课","teacher":"模拟教师","building":"北教","classroom":"北教北教303",
            "weekday":2,"startPeriod":1,"endPeriod":2,"periods":[1,2],"teachingWeeks":[3,4,6,7,8],
            "weekType":"UNKNOWN","weekRanges":[
                {"startWeek":3,"endWeek":4,"weekType":"UNKNOWN"},
                {"startWeek":6,"endWeek":8,"weekType":"UNKNOWN"}
            ],
            "rawWeekText":"3-4,6-8(周)[1-2节]","rawText":"模拟课\n3-4,6-8(周)[1-2节]",
            "warnings":["NO_EXPLICIT_WEEK_PARITY","FUTURE_WARNING"]
        }"""
    }
}
