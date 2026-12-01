package org.wikipedia.ro.translit;

import static org.junit.Assert.assertEquals;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

import com.ibm.icu.text.Transliterator;
import com.ibm.icu.util.ULocale;

public class IcuRuleBuilderTest {

    @Test
    public void buildRulesIgnoresNullAndNonObjectValues() {
        Map<String, TransliterationValue> langMap = new LinkedHashMap<>();
        langMap.put("a", null);
        langMap.put("b", TransliterationValue.unsupported());

        String rules = IcuRuleBuilder.buildRules(langMap, ULocale.ENGLISH);
        assertEquals("", rules);
    }

    @Test
    public void ruleEscapeEscapesApostropheAndUnderscore() {
        assertEquals("''" + "'_" + "'", IcuRuleBuilder.ruleEscape("'_"));
    }

    @Test
    public void setEscapeEscapesSetMetacharactersViaReflection() throws Exception {
        Method method = IcuRuleBuilder.class.getDeclaredMethod("setEscape", String.class);
        method.setAccessible(true);
        String result = (String) method.invoke(null, "[]^-'");
        assertEquals("\\[\\]\\^\\-\\'", result);
    }

    /**
     * When character A has an 'ah' rule keyed on character B, and B has a 'bh' rule keyed on A's
     * ORIGINAL source character (as Wikipedia's Lua transliteration data does), a plain lookbehind
     * on B built from A's *plain* 'def' output alone would fail to match whenever A actually took
     * its 'ah' branch (since A's 'ah' output can differ from its 'def' output). IcuRuleBuilder must
     * accept EITHER of A's possible outputs in B's lookbehind. Crucially, when A ALSO has its own
     * 'bh' (word-start) override that takes precedence over its 'ah' rule for a given occurrence,
     * B's lookbehind must still recognize A regardless of which of A's own rules actually fired.
     */
    @Test
    public void buildRulesAcceptsChainedAhOutputInSubsequentBhLookbehind() {
        Map<String, TransliterationValue> langMap = new LinkedHashMap<>();
        // 'a' normally outputs "o"; at word start it outputs "wo" (bh takes precedence over ah);
        // immediately before 'b' it outputs "u" (ah override).
        // 'b' is deleted whenever the ORIGINAL preceding character was 'a' - regardless of which
        // of 'a's own outputs ("o", "wo", or "u") actually appears in the transliterated buffer.
        langMap.put("a", TransliterationValue.object(Map.of(
                "def", TransliterationValue.text("o"),
                "bh", TransliterationValue.object(Map.of("", TransliterationValue.text("wo"), " ", TransliterationValue.text("wo"))),
                "ah", TransliterationValue.object(Map.of("b", TransliterationValue.text("u"))))));
        langMap.put("b", TransliterationValue.object(Map.of(
                "def", TransliterationValue.text("v"),
                "bh", TransliterationValue.object(Map.of("a", TransliterationValue.text(""))))));

        String rules = IcuRuleBuilder.buildRules(langMap, ULocale.ENGLISH);
        Transliterator t = Transliterator.createFromRules("Test", rules, Transliterator.FORWARD);

        assertEquals("xu", t.transliterate("xab")); // mid-word: 'a' takes its 'ah' branch ("u"), 'b' still deletes
        assertEquals(" wo", t.transliterate(" ab")); // word-start: 'a' takes its 'bh' branch ("wo"), 'b' still deletes
        assertEquals("xoc", t.transliterate("xac")); // 'a' not followed by 'b': plain 'def', 'b' rule irrelevant
    }

    @Test
    public void dashesActAsWordBoundariesInBeforeAndAfterContexts() {
        Map<String, TransliterationValue> langMap = new LinkedHashMap<>();
        // 'a': "y" normally, "x" at word start (bh), "z" at word end (ah).
        langMap.put("a", TransliterationValue.object(Map.of(
                "def", TransliterationValue.text("y"),
                "bh", TransliterationValue.object(Map.of("", TransliterationValue.text("x"), " ", TransliterationValue.text("x"))),
                "ah", TransliterationValue.object(Map.of("", TransliterationValue.text("z"), " ", TransliterationValue.text("z"))))));
        langMap.put("b", TransliterationValue.text("b"));

        String rules = IcuRuleBuilder.buildRules(langMap, ULocale.ENGLISH);
        Transliterator t = Transliterator.createFromRules("Test", rules, Transliterator.FORWARD);

        assertEquals("byb", t.transliterate("bab"));           // mid-word: unaffected
        assertEquals("b-xb", t.transliterate("b-ab"));         // after a hyphen: word start
        assertEquals("bz-b", t.transliterate("ba-b")); // before a hyphen: word end
        assertEquals("b\u2013xb", t.transliterate("b\u2013ab")); // en dash: word start
        assertEquals("bz\u2014b", t.transliterate("ba\u2014b"));  // em dash: word end
    }
}
