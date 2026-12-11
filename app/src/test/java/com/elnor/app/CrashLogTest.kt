package com.elnor.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The report of a crash (CrashLog): its text, and saving, reading and removing it. */
class CrashLogTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val info = "Elnor 1.0 | Android 14 (API 34) | Test Phone"

    @Test
    fun theReportHasThePhoneThreadAndTheReason() {
        val text = CrashLog.format(info, "main", IllegalStateException("something broke"), 0L)

        assertTrue(text.startsWith(info))
        assertTrue(text.contains("Thread: main"))
        assertTrue(text.contains("java.lang.IllegalStateException: something broke"))
    }

    @Test
    fun theCausedByPartIsKept() {
        val error = RuntimeException("outer", IllegalArgumentException("the real reason"))

        val text = CrashLog.format(info, "main", error, 0L)

        assertTrue(text.contains("Caused by: java.lang.IllegalArgumentException: the real reason"))
    }

    @Test
    fun aVeryLongReportIsShortened_andTheEndWithTheRealReasonStays() {
        val error = RuntimeException("outer " + "x".repeat(50_000), IllegalStateException("the real reason"))

        val text = CrashLog.format(info, "main", error, 0L)

        assertTrue("not shortened: ${text.length}", text.length <= CrashLog.MAX_CHARS)
        assertTrue(text.startsWith(info)) // the beginning stays
        assertTrue(text.contains("middle of the report was cut"))
        assertTrue(text.contains("the real reason")) // the end stays
    }

    @Test
    fun aShortReportIsNotChanged() {
        val text = CrashLog.format(info, "main", RuntimeException("short"), 0L)

        assertFalse(text.contains("was cut"))
    }

    @Test
    fun aSavedReportCanBeReadAndThenRemoved() {
        val file = File(folder.root, "last_crash.txt")
        assertNull(CrashLog.read(file)) // nothing saved yet

        CrashLog.write(file, "the report")
        assertEquals("the report", CrashLog.read(file))

        CrashLog.clear(file)
        assertNull(CrashLog.read(file))
        assertFalse(file.exists())
    }

    @Test
    fun aNewReportReplacesTheOldOne() {
        val file = File(folder.root, "last_crash.txt")
        CrashLog.write(file, "first")
        CrashLog.write(file, "second")

        assertEquals("second", CrashLog.read(file))
    }

    @Test
    fun anEmptyFileIsNotAReport() {
        val file = folder.newFile("last_crash.txt")

        assertNull(CrashLog.read(file))
    }

    @Test
    fun removingAMissingFileDoesNotFail() {
        val file = File(folder.root, "none.txt")

        CrashLog.clear(file) // must not throw

        assertFalse(file.exists())
    }
}
