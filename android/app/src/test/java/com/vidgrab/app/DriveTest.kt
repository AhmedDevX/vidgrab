package com.vidgrab.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Drive share links people actually paste, and the link the app has to hand to the engine and to its saver. */
class DriveTest {

    private val id = "0ByeS4oOUV-49Zzh4R1J6R09zazQ"
    private val want = "https://drive.usercontent.google.com/download?id=" + id + "&export=download&confirm=t"

    @Test fun viewerLink() {
        assertEquals(want, Drive.normalise("https://drive.google.com/file/d/$id/view?usp=sharing"))
    }

    @Test fun ucLink() {
        assertEquals(want, Drive.normalise("https://drive.google.com/uc?export=download&id=$id"))
    }

    @Test fun openLink() {
        assertEquals(want, Drive.normalise("https://drive.google.com/open?id=$id"))
    }

    @Test fun docsLinks() {
        assertEquals(want, Drive.normalise("https://docs.google.com/document/d/$id/edit"))
        assertEquals(want, Drive.normalise("https://docs.google.com/spreadsheets/d/$id/edit#gid=0"))
        assertEquals(want, Drive.normalise("https://docs.google.com/presentation/d/$id/edit"))
    }

    @Test fun confirmLinkIsAlreadyRight() {
        assertEquals(want, Drive.normalise(want))
    }

    @Test fun otherSitesUntouched() {
        val youtube = "https://youtube.com/watch?v=UmVtK8RThj0"
        assertEquals(youtube, Drive.normalise(youtube))
        assertFalse(Drive.isDrive(youtube))
        assertNull(Drive.idOf(youtube))
    }

    @Test fun driveLinkWithNoIdIsLeftAlone() {
        val home = "https://drive.google.com/drive/my-drive"
        assertEquals(home, Drive.normalise(home))
        assertNull(Drive.idOf(home))
    }

    @Test fun cookieIsDroppedOnlyWhenTheHostChanges() {
        assertTrue(Drive.hostChanged("https://drive.google.com/uc?export=download&id=$id", want))
        assertFalse(Drive.hostChanged(want, want))
    }
}
