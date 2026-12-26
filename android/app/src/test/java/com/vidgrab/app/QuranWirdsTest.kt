package com.vidgrab.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The saved wirds, checked as plain data: no Android, no device.
 *
 *  What he does on the phone is save a page under a name, open one of them, rename it and delete it, so those four
 *  are the cases here, together with the two ways the list could quietly go wrong: two wirds with one name, and a
 *  stored value that no longer parses taking the whole list with it.
 */
class QuranWirdsTest {

    private fun w(name: String, page: Int) = QuranWirds.Wird(name, page)

    @Test
    fun aSavedListComesBackTheSameInTheSameOrder() {
        val list = listOf(w("ورد الفجر", 2), w("ورد الجمعة", 604), w("ورد part one", 100))
        assertEquals(list.map { it.toString() }, QuranWirds.parse(QuranWirds.encode(list)).map { it.toString() })
    }

    @Test
    fun aNameHeTypesCanHoldAnythingAndStillComesBack() {
        val name = "ورد \"الكهف\"  يوم\tالجمعة"
        val back = QuranWirds.parse(QuranWirds.encode(QuranWirds.put(emptyList(), name, 293)))
        assertEquals(1, back.size)
        assertEquals("ورد \"الكهف\" يوم الجمعة", back[0].name)   // the tab is flattened, nothing else is lost
        assertEquals(293, back[0].page)
    }

    @Test
    fun savingANewNameAddsItAndSavingTheSameNameMovesIt() {
        var list = QuranWirds.put(emptyList(), "ورد أ", 10)
        list = QuranWirds.put(list, "ورد ب", 20)
        assertEquals(2, list.size)
        list = QuranWirds.put(list, "ورد أ", 50)
        assertEquals(2, list.size)
        assertEquals(50, list.first { it.name == "ورد أ" }.page)
        assertEquals(listOf("ورد أ", "ورد ب"), list.map { it.name })   // order does not jump when one is updated
    }

    @Test
    fun anEmptyNameSavesNothing() {
        assertEquals(0, QuranWirds.put(emptyList(), "   ", 10).size)
        assertEquals(listOf(w("ورد", 10)).map { it.toString() },
            QuranWirds.put(listOf(w("ورد", 10)), "\n\t ", 20).map { it.toString() })
    }

    @Test
    fun aPageOutsideTheMushafIsPulledBackInsideIt() {
        assertEquals(1, QuranWirds.put(emptyList(), "أ", 0)[0].page)
        assertEquals(604, QuranWirds.put(emptyList(), "ب", 9999)[0].page)
    }

    @Test
    fun renamingKeepsThePageAndRefusesAnotherWirdsName() {
        val list = listOf(w("ورد أ", 10), w("ورد ب", 20))
        val renamed = QuranWirds.rename(list, 0, "ورد الكهف")
        assertEquals("ورد الكهف", renamed[0].name)
        assertEquals(10, renamed[0].page)
        // The same name as the other wird is refused, so the list never shows two rows reading the same.
        assertEquals(list.map { it.toString() }, QuranWirds.rename(list, 0, "ورد ب").map { it.toString() })
        // An empty name is refused too, and so is an index that is not there.
        assertEquals(list.map { it.toString() }, QuranWirds.rename(list, 0, "  ").map { it.toString() })
        assertEquals(list.map { it.toString() }, QuranWirds.rename(list, 7, "س").map { it.toString() })
        assertTrue(QuranWirds.nameTaken(list, "ورد ب"))
        assertFalse(QuranWirds.nameTaken(list, "ورد ب", exceptIndex = 1))
    }

    @Test
    fun deletingRemovesOnlyThatWird() {
        val list = listOf(w("أ", 1), w("ب", 2), w("ج", 3))
        assertEquals(listOf("أ", "ج"), QuranWirds.remove(list, 1).map { it.name })
        assertEquals(3, QuranWirds.remove(list, 9).size)
    }

    @Test
    fun thePageHeIsOnIsFoundSoTheSheetCanSayItIsAlreadySaved() {
        val list = listOf(w("أ", 10), w("ب", 20))
        assertEquals("ب", QuranWirds.atPage(list, 20)?.name)
        assertNull(QuranWirds.atPage(list, 30))
    }

    @Test
    fun aValueThatNoLongerParsesReadsAsNoWirdsInsteadOfBreakingTheScreen() {
        assertEquals(0, QuranWirds.parse("not json at all").size)
        assertEquals(0, QuranWirds.parse("[{\"n\":\"\",\"p\":5}]").size)        // no name
        assertEquals(0, QuranWirds.parse("[{\"n\":\"x\",\"p\":0}]").size)       // not a page
        assertEquals(0, QuranWirds.parse(null).size)
        assertEquals(0, QuranWirds.parse("").size)
    }

    @Test
    fun aRepeatedNameInAStoredValueKeepsTheFirstOneOnly() {
        val back = QuranWirds.parse("[{\"n\":\"ورد\",\"p\":5},{\"n\":\"ورد\",\"p\":9}]")
        assertEquals(1, back.size)
        assertEquals(5, back[0].page)
    }

    @Test
    fun theListIsCappedRatherThanGrowingWithoutEnd() {
        var list = emptyList<QuranWirds.Wird>()
        for (i in 1..(QuranWirds.MAX + 20)) list = QuranWirds.put(list, "ورد $i", i)
        assertEquals(QuranWirds.MAX, list.size)
        assertEquals(QuranWirds.MAX, QuranWirds.parse(QuranWirds.encode(list)).size)
    }
}
