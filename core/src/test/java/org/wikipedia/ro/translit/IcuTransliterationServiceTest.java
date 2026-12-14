package org.wikipedia.ro.translit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.BeforeClass;
import org.junit.Test;

public class IcuTransliterationServiceTest {

    /**
     * Minimal inline Lua covering the characters needed by the tests below.
     * Serbian: а б в у љ  (for "ljubav" / "Ljubav")
     * Russian: м а к з ы я with context rules  (for "iazîk" and "maiak")
     * Armenian: ա յ ր ո ւ մ, with ո/ււ using the same chained ah/bh context pattern
     * (bh keyed on the ORIGINAL source character) found in the real Wikipedia
     * transliteration data, for the ու digraph  (for "Airum")
     * Alias:   sr-Cyrl -> sr
     */
    private static final String TEST_LUA =
            "local map = {\n" +
            "  ['sr'] = {\n" +
            "    ['\u0430'] = 'a', ['\u0431'] = 'b', ['\u0432'] = 'v',\n" +
            "    ['\u0443'] = 'u', ['\u0459'] = 'lj'\n" +
            "  },\n" +
            "  ['ru'] = {\n" +
            "    ['\u043c'] = 'm', ['\u0430'] = 'a', ['\u043a'] = 'k',\n" +
            "    ['\u0437'] = 'z', ['\u044b'] = '\u00ee',\n" +
            "    ['\u044f'] = { def = 'ea',\n" +
            "      bh = { [''] = 'ia', [' '] = 'ia', ['\u0430'] = 'ia' } }\n" +
            "  },\n" +
            "  ['uk'] = {\n" +
            "    ['\u0430'] = 'a', ['\u0431'] = 'b', ['\u0432'] = 'v', ['\u0434'] = 'd',\n" +
            "    ['\u0456'] = 'i', ['\u043a'] = 'k', ['\u043b'] = 'l', ['\u043e'] = 'o',\n" +
            "    ['\u0440'] = 'r', ['\u0441'] = 's', ['\u0448'] = '\u0219', ['\u044c'] = '',\n" +
            "    ['\u0439'] = 'i', ['\u0446'] = '\u021b', ['\u0444'] = 'f',\n" +
            "    ['\u0438'] = { def = '\u00e2', bh = { [''] = '\u00ee', [' '] = '\u00ee' },\n" +
            "      ah = { [''] = '\u00ee', [' '] = '\u00ee' } },\n" +
            "    ['\u044f'] = { def = 'ea', bh = { [''] = 'ia', [' '] = 'ia',\n" +
            "      ['\u0439'] = 'ia', ['\u0456'] = 'a', ['\u044c'] = 'ia' } }\n" +
            "  },\n" +
            "  ['hy'] = {\n" +
            "    ['\u0561'] = 'a', ['\u0575'] = 'i', ['\u0580'] = 'r', ['\u0574'] = 'm',\n" +
            "    ['\u0578'] = { def = 'o', ah = { ['\u0582'] = 'u' } },\n" +
            "    ['\u0582'] = { def = 'v', bh = { ['\u0578'] = '' } }\n" +
            "  }\n" +
            "}\n" +
            "map['sr-Cyrl'] = map['sr']\n" +
            "return map";

    private static IcuTransliterationService service;

    @BeforeClass
    public static void setUp() {
        service = IcuTransliterationService.fromLuaContent(TEST_LUA);
    }

    @Test
    public void supportsConfiguredLanguage() {
        assertTrue(service.isTransliterationSupported("sr"));
        assertTrue(service.isTransliterationSupported("sr-Cyrl"));
    }

    @Test
    public void transliteratesSerbianSimpleSequence() {
        // љубав -> ljubav
        assertEquals("ljubav", service.transliterate("\u0459\u0443\u0431\u0430\u0432", "sr"));
    }

    @Test
    public void transliteratesUppercaseCharactersUsingIcuCaseLogic() {
        // Љубав -> Ljubav
        assertEquals("Ljubav", service.transliterate("\u0409\u0443\u0431\u0430\u0432", "sr"));
    }

    @Test
    public void transliteratesRussianContextualRuleForYaAtWordStart() {
        // язык -> iazîk  (я at word start uses bh[' ']='ia')
        assertEquals("iaz\u00eek", service.transliterate("\u044f\u0437\u044b\u043a", "ru"));
    }

    @Test
    public void transliteratesRussianContextualRuleForYaAfterVowel() {
        // маяк -> maiak  (я after а uses bh['а']='ia')
        assertEquals("maiak", service.transliterate("\u043c\u0430\u044f\u043a", "ru"));
    }

    @Test
    public void transliteratesArmenianWordWithOuDigraph() {
        // Այրում -> Airum  (ո followed by ւ collapses to the single 'u' sound)
        assertEquals("Airum", service.transliterate("\u0531\u0575\u0580\u0578\u0582\u0574", "hy"));
    }

    @Test
    public void transliterateNullReturnsNull() {
        assertNull(service.transliterate(null, "sr"));
    }

    @Test
    public void unsupportedLanguageThrows() {
        try {
            service.transliterate("test", "xx");
            fail("Expected IllegalArgumentException for unsupported language");
        } catch (IllegalArgumentException ex) {
            assertTrue(ex.getMessage().contains("Transliteration from language xx not supported"));
        }
    }

    @Test
    public void transliteratesUkrainianWordsJoinedByHyphen() {
        // Слобода-Яришівська -> Sloboda-Iarâșivska
        // (Я after the hyphen is the first letter of a word, so it gives "Ia" and not "Ea")
        assertEquals("Sloboda-Iar\u00e2\u0219ivska", service.transliterate(
                "\u0421\u043b\u043e\u0431\u043e\u0434\u0430-\u042f\u0440\u0438\u0448\u0456\u0432\u0441\u044c\u043a\u0430", "uk"));
    }

    @Test
    public void dashBeforeLetterMakesItWordInitial() {
        // я after a hyphen -> ia (word start); mid-word -> ea (no rule covers it in this test data)
        assertEquals("a-ia", service.transliterate("\u0430-\u044f", "uk"));
        assertEquals("ea", service.transliterate("\u0430\u044f", "uk").substring(1));
    }

    @Test
    public void dashAfterLetterMakesItWordFinal() {
        // и before a hyphen (word end) -> î, just like before a space
        assertEquals("r\u00ee-r\u00ee", service.transliterate("\u0440\u0438-\u0440\u0438", "uk"));
        assertEquals("r\u00ee r\u00ee", service.transliterate("\u0440\u0438 \u0440\u0438", "uk"));
    }

    @Test
    public void everyKindOfDashSeparatesWords() {
        String[] dashes = {"-", "\u2010", "\u2011", "\u2012", "\u2013", "\u2014", "\u2015", "\u2212"};
        for (String dash : dashes) {
            assertEquals("Dash U+" + Integer.toHexString(dash.codePointAt(0)),
                    "r\u00ee" + dash + "ia", service.transliterate("\u0440\u0438" + dash + "\u044f", "uk"));
        }
    }

    @Test
    public void dashAtStartOrEndOfTextStillWorks() {
        assertEquals("-ia", service.transliterate("-\u044f", "uk"));
        assertEquals("r\u00ee-", service.transliterate("\u0440\u0438-", "uk"));
    }

    /** й and і both give "i", but я after them must still follow the ORIGINAL letter. */
    @Test
    public void yaAfterLettersWithSameOutputFollowsOriginalLetter() {
        // Філіція
        assertEquals("Fili\u021bia", service.transliterate(
                "\u0424\u0456\u043b\u0456\u0446\u0456\u044f", "uk"));
        assertEquals("FILI\u021aIA", service.transliterate(
                "\u0424\u0406\u041b\u0406\u0426\u0406\u042f", "uk"));
        // Лойя
        assertEquals("Loiia", service.transliterate("\u041b\u043e\u0439\u044f", "uk"));
    }

    /** ь has no output, so я after it can only be recognized from the source text. */
    @Test
    public void yaAfterSoftSignFollowsOriginalLetter() {
        // Ільяшівка
        assertEquals("Ilia\u0219ivka", service.transliterate(
                "\u0406\u043b\u044c\u044f\u0448\u0456\u0432\u043a\u0430", "uk"));
    }
}
