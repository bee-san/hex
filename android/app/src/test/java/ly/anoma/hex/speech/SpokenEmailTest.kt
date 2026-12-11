package ly.anoma.hex.speech

import org.junit.Assert.assertEquals
import org.junit.Test

/** Email addresses read out the way most people say them become real addresses (#2882). */
class SpokenEmailTest {
    private fun said(text: String) = SpokenCleanup.symbols(text, "en")

    @Test fun aPlainAtBetweenANameAndADomainIsAnAddress() {
        assertEquals("jane@example.com", said("jane at example dot com"))
        assertEquals("Write to jane.doe@example.com.", said("Write to jane dot doe at example dot com."))
        assertEquals("bob@mail.example.co.uk", said("Bob at mail dot example dot co dot uk"))
        assertEquals("jane@example.com", said("jane at example.com"))
    }

    @Test fun underscoreDashHyphenAndPlusJoinTheName() {
        assertEquals("jane_doe@gmail.com", said("jane underscore doe at gmail dot com"))
        assertEquals("jane-doe@gmail.com", said("jane dash doe at gmail dot com"))
        assertEquals("jane-doe@gmail.com", said("jane hyphen doe at gmail dot com"))
        assertEquals("jane+news@gmail.com", said("jane plus news at gmail dot com"))
        assertEquals("j.r_smith@outlook.com", said("j dot r underscore smith at outlook dot com"))
    }

    @Test fun anAtThatIsSpeechStaysWords() {
        assertEquals("look at google dot com", said("look at google dot com"))
        assertEquals("email me at work", said("email me at work"))
        assertEquals("we met at the cafe", said("we met at the cafe"))
        assertEquals("see you at 5 dot 30", said("see you at 5 dot 30"))
        // Not a top-level domain: a file, not an address.
        assertEquals("jane at notes dot txt", said("jane at notes dot txt"))
    }

    @Test fun theOlderMarkersStillWork() {
        assertEquals("john@gmail.com", said("John at the rate Gmail dot com"))
        assertEquals("@ hex", said("at sign hex"))
        assertEquals("john@gmail.com @yahoo.com", said("john at the rate gmail.com at the rate yahoo.com"))
    }

    @Test fun twoAddressesInOneDictation() {
        assertEquals("Send it to jane@example.com and bob@example.org", said("Send it to jane at example dot com and bob at example dot org"))
    }
}
