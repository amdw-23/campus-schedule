package com.example.campusschedule.importing.ocr

import com.example.campusschedule.importing.ImportRow

internal fun resolveHohaiCourseGroups(candidates: List<HohaiCourseCandidate>): List<ImportRow> {
    val selected = mutableListOf<HohaiCourseCandidate>()
    for (candidate in candidates) {
        val match = selected.indexOfFirst { isCrossSectionRepeat(it, candidate) }
        if (match < 0) {
            selected.add(candidate)
        } else if (candidate.row.issue == null && selected[match].row.issue != null) {
            selected[match] = candidate
        }
    }
    return selected.map { it.row }
}

private fun isCrossSectionRepeat(a: HohaiCourseCandidate, b: HohaiCourseCandidate): Boolean {
    if (!a.explicitPeriods || !b.explicitPeriods || a.section == b.section) return false
    val left = a.row.course
    val right = b.row.course
    if (left.day != right.day || left.startPeriod != right.startPeriod || left.endPeriod != right.endPeriod) return false
    val slots = left.startPeriod..left.endPeriod
    if (listOf(a.section, b.section).none { section -> hohaiSectionPeriods[section].any { it in slots } }) return false
    val lowerSection = minOf(a.section, b.section)
    val upperSection = maxOf(a.section, b.section)
    // The portal can repeat a class ending at period 8 in the fourth band.
    if (hohaiSectionPeriods[lowerSection].last < slots.first ||
        hohaiSectionPeriods[upperSection].first > slots.last + 1
    ) return false
    if (left.weekRanges.isEmpty() || left.weekRanges.toSet() != right.weekRanges.toSet()) return false
    val leftTitle = comparisonKey(left.name)
    val rightTitle = comparisonKey(right.name)
    val leftTeacher = comparisonKey(left.teacher)
    val rightTeacher = comparisonKey(right.teacher)
    val leftRoom = comparisonKey(left.location)
    val rightRoom = comparisonKey(right.location)
    if (leftTitle == rightTitle && leftTeacher == rightTeacher && leftRoom == rightRoom) return true
    // Near matches need independent corroboration from the teacher or room.
    return similar(leftTitle, rightTitle) &&
        ((leftTeacher.isNotEmpty() && leftTeacher == rightTeacher && similar(leftRoom, rightRoom)) ||
            (leftRoom.isNotEmpty() && leftRoom == rightRoom && similar(leftTeacher, rightTeacher)))
}

private fun comparisonKey(text: String?): String =
    text?.let(::normalizeHohaiText)?.filter(Char::isLetterOrDigit).orEmpty()

private fun similar(left: String, right: String): Boolean {
    if (left == right) return true
    if (minOf(left.length, right.length) < 4 || kotlin.math.abs(left.length - right.length) > 1) return false
    val shorter = if (left.length <= right.length) left else right
    val longer = if (left.length <= right.length) right else left
    val mismatch = shorter.indices.firstOrNull { shorter[it] != longer[it] } ?: return true
    val offset = if (shorter.length == longer.length) 0 else 1
    return shorter.substring(mismatch + (1 - offset)) == longer.substring(mismatch + 1)
}
