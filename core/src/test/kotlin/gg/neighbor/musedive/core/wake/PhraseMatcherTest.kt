package gg.neighbor.musedive.core.wake

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PhraseMatcherTest {
    @Test fun matchesAcrossSpellings() {
        assertTrue(PhraseMatcher.matches("يَا لانا", "يا لانا"))
        assertTrue(PhraseMatcher.matches("طب يالانا افتحي", "يا لانا"))
        assertTrue(PhraseMatcher.matches("يا لانا", "يالانا"))
        assertTrue(PhraseMatcher.matches("إصحي يا لانا،", "اصحى يا لانا"))
    }

    @Test fun doesNotMatchInsideOtherWords() {
        assertFalse(PhraseMatcher.matches("يا لانادا", "يا لانا"))
        assertFalse(PhraseMatcher.matches("هيا لانا", "يا لانا"))
        assertFalse(PhraseMatcher.matches("يا", "يا لانا"))
        assertFalse(PhraseMatcher.matches("اي حاجه", "  "))
    }
}
