package app.rcstext

import app.rcstext.data.ComputerResult
import app.rcstext.data.HomeComputer
import app.rcstext.data.readFound
import app.rcstext.notify.ComputerBackupJob
import app.rcstext.utils.pairingProof
import app.rcstext.utils.tidyCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeComputerTest {
    @Test fun codesAreReadHoweverTheyAreTyped() {
        assertEquals("K7QM2XPD9FTA", tidyCode("k7qm-2xpd 9fta"))
        assertEquals("0011AAAA2222", tidyCode("oOil-aaaa-2222"))
        assertNull(tidyCode("K7QM-2XPD"))
        assertNull(tidyCode("UUUU-UUUU-UUUU"))
    }

    /** The same example is in pc/backup_test.go. */
    @Test fun theProofMatchesTheComputers() =
        assertEquals("f4aedcd3fd1a28cb4e39432fad6679a08b8354eef74d752cf729352f9123d6de", pairingProof("K7QM2XPD9FTA", "phone", "abc"))

    @Test fun aComputerIsKeptWhole() {
        val computer = HomeComputer("Desk", listOf("192.0.2.1", "198.51.100.2"), 47820, "ab", "cd")
        assertEquals(computer, HomeComputer.decode(computer.encode()))
    }

    @Test fun onlyRealAnswersCount() {
        assertEquals("Desk", readFound("MMR-HERE-1\n47820\nDesk", "192.0.2.1")?.name)
        assertNull(readFound("SOMETHING\n47820\nDesk", "192.0.2.1"))
        assertNull(readFound("MMR-HERE-1\n99999\nDesk", "192.0.2.1"))
        assertNull(readFound("", "192.0.2.1"))
    }

    @Test fun beingAwayIsNoProblemAtFirst() {
        val day = 86_400_000L
        assertFalse(ComputerBackupJob.isWorthTelling(ComputerResult.NOT_FOUND, 10 * day, 11 * day))
        assertTrue(ComputerBackupJob.isWorthTelling(ComputerResult.NOT_FOUND, 10 * day, 14 * day))
        assertTrue(ComputerBackupJob.isWorthTelling(ComputerResult.FULL, 10 * day, 10 * day))
        assertFalse(ComputerBackupJob.isWorthTelling(ComputerResult.STOPPED, 0, 10 * day))
    }
}
