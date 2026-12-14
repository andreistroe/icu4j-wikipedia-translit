package org.wikipedia.ro.translit;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import com.ibm.icu.lang.UCharacter;
import com.ibm.icu.util.ULocale;

/**
 * Builds ICU rule strings from one language transliteration map.
 *
 * <p>Use this class when creating a {@link com.ibm.icu.text.Transliterator} from map data
 * loaded by this library.
 */
public final class IcuRuleBuilder {

    // _ = "any character" wildcard, : = used in UnicodeSet property expressions [:Prop:]
    private static final String RULE_METACHARACTERS = "{}><()=!@~&|^[];$#'\\_: \t\n\r";
    private static final String SET_METACHARACTERS = "[]\\^-'";

    /**
     * Code points that count as a word boundary in context rules: the space plus every dash.
     * Wikipedia's Lua module treats any dash like a space, so a letter right after a dash is
     * the first letter of a word and a letter right before it is the last letter of a word.
     */
    private static final int[] WORD_SEPARATOR_CODE_POINTS = {
        0x0020, // space
        0x002D, // hyphen-minus
        0x058A, // Armenian hyphen
        0x05BE, // Hebrew maqaf
        0x1806, // Mongolian todo soft hyphen
        0x2010, // hyphen
        0x2011, // non-breaking hyphen
        0x2012, // figure dash
        0x2013, // en dash
        0x2014, // em dash
        0x2015, // horizontal bar
        0x2212, // minus sign
        0x2E3A, // two-em dash
        0x2E3B, // three-em dash
        0xFE58, // small em dash
        0xFE63, // small hyphen-minus
        0xFF0D  // fullwidth hyphen-minus
    };

    /** ICU set pattern matching a space or any dash (all code points are BMP). */
    private static final String WORD_BOUNDARY_PATTERN = buildWordBoundaryPattern();

    private static String buildWordBoundaryPattern() {
        StringBuilder sb = new StringBuilder("[");
        for (int cp : WORD_SEPARATOR_CODE_POINTS) {
            sb.append(String.format("\\u%04X", cp));
        }
        return sb.append(']').toString();
    }

    private IcuRuleBuilder() {
    }

    /**
     * Converts a single language map into an ICU4J rule string.
     *
     * @param langMap transliteration entries for one language code
     * @param locale locale used for language-aware case expansion
     * @return ICU rule text consumable by Transliterator.createFromRules
     */
    public static String buildRules(Map<String, TransliterationValue> langMap, ULocale locale) {
        Map<String, String> simpleOut = buildSimpleOutputMap(langMap, locale);
        Map<String, Map<String, String>> ahOutputsByChar = buildAhOutputsMap(langMap, locale);
        StringBuilder rules = new StringBuilder();
        Set<String> seenLhs = new HashSet<>();
        Map<String, Set<String>> pairedBhKeys = appendPairRules(langMap, locale, rules, seenLhs);
        for (Map.Entry<String, TransliterationValue> entry : langMap.entrySet()) {
            appendRulesForChar(entry.getKey(), entry.getValue(), null, null,
                    pairedBhKeys.getOrDefault(entry.getKey(), Set.of()),
                    locale, rules, seenLhs, simpleOut, ahOutputsByChar);
        }
        return rules.toString();
    }

    /**
     * Emits two-character rules for 'bh' contexts, so that they match the ORIGINAL preceding
     * character as the Lua module does, instead of a lookbehind on its transliteration.
     * Lookbehind cannot tell apart preceding characters with the same output (Ukrainian
     * й and і both give "i", but я after them gives "ia" and "a") and never matches a
     * preceding character whose output is empty (ь before я).
     *
     * <p>A pair is only emitted when the preceding character's output does not depend on its
     * own context (no 'bh', and no 'ah' for the current character); other cases keep the
     * lookbehind rules. The pair rules are emitted first so ICU tries them before the
     * single-character rules of the preceding character.
     *
     * @return for each current character, the 'bh' keys now handled by pair rules
     */
    private static Map<String, Set<String>> appendPairRules(
            Map<String, TransliterationValue> langMap, ULocale locale,
            StringBuilder rules, Set<String> seenLhs) {
        Map<String, Set<String>> paired = new HashMap<>();
        for (Map.Entry<String, TransliterationValue> entry : langMap.entrySet()) {
            String srcChar = entry.getKey();
            TransliterationValue rule = entry.getValue();
            TransliterationValue bh = rule != null && rule.isObject() ? rule.get("bh") : null;
            if (bh == null || !bh.isObject()) {
                continue;
            }
            for (Map.Entry<String, TransliterationValue> bhEntry : bh.fields().entrySet()) {
                String prevChar = bhEntry.getKey();
                TransliterationValue target = bhEntry.getValue();
                if (prevChar.isBlank() || target == null || !target.isText()) {
                    continue;
                }
                String prevOutput = contextFreeOutputBefore(langMap.get(prevChar), srcChar);
                if (prevOutput == null) {
                    continue;
                }
                for (String prev : caseVariants(prevChar, locale)) {
                    String prevTarget = prev.equals(prevChar) ? prevOutput : ucfirst(prevOutput);
                    for (String cur : caseVariants(srcChar, locale)) {
                        String curTarget = cur.equals(srcChar) ? target.asText() : ucfirst(target.asText());
                        String lhs = ruleEscape(prev + cur);
                        if (seenLhs.add(lhs)) {
                            rules.append(lhs).append(" > ");
                            String output = prevTarget + curTarget;
                            if (!output.isEmpty()) {
                                rules.append(ruleEscape(output));
                            }
                            rules.append(" ;\n");
                        }
                    }
                }
                paired.computeIfAbsent(srcChar, k -> new HashSet<>()).add(prevChar);
            }
        }
        return paired;
    }

    /**
     * Output of the preceding character when followed by {@code nextChar}, or null if that
     * output depends on further context and a pair rule would therefore be unsafe.
     */
    private static String contextFreeOutputBefore(TransliterationValue prevRule, String nextChar) {
        if (prevRule == null) {
            return null;
        }
        if (prevRule.isText()) {
            return prevRule.asText();
        }
        if (!prevRule.isObject() || prevRule.get("bh") != null) {
            return null;
        }
        TransliterationValue ah = prevRule.get("ah");
        if (ah != null && ah.isObject() && ah.fields().containsKey(nextChar)) {
            return null;
        }
        TransliterationValue def = prevRule.get("def");
        return def != null && def.isText() ? def.asText() : null;
    }

    private static Set<String> caseVariants(String ch, ULocale locale) {
        Set<String> variants = new LinkedHashSet<>();
        variants.add(ch);
        String upper = UCharacter.toUpperCase(locale, ch);
        if (upper.codePointCount(0, upper.length()) == 1) {
            variants.add(upper);
        }
        return variants;
    }

    /**
     * For each character that has an 'ah' (after-context) rule, records its context-specific
     * output keyed by the following character. Wikipedia's Lua transliteration engine always
     * evaluates bh/ah context against the ORIGINAL source text, regardless of what has already
     * been transliterated. ICU's rule engine, however, evaluates lookbehind against
     * already-transliterated output text (since rules apply left-to-right over the same buffer).
     * So when character A has an 'ah' override for the immediately following character B, AND B
     * has a 'bh' rule keyed on A, B's lookbehind must accept EITHER of A's possible outputs
     * (its plain 'def' output, used everywhere else, or this specific 'ah' override, used only
     * when A is immediately followed by B) &mdash; not just the plain 'def' output alone. This map
     * supplies that extra alternative to {@link #lookbehindPattern}.
     */
    private static Map<String, Map<String, String>> buildAhOutputsMap(
            Map<String, TransliterationValue> langMap, ULocale locale) {
        Map<String, Map<String, String>> out = new HashMap<>();
        for (Map.Entry<String, TransliterationValue> entry : langMap.entrySet()) {
            TransliterationValue rule = entry.getValue();
            if (rule == null || !rule.isObject()) {
                continue;
            }
            TransliterationValue ah = rule.get("ah");
            if (ah == null || !ah.isObject()) {
                continue;
            }
            Map<String, String> byNextChar = new HashMap<>();
            for (Map.Entry<String, TransliterationValue> ahEntry : ah.fields().entrySet()) {
                String output = simpleTextOf(ahEntry.getValue());
                if (output != null) {
                    byNextChar.put(ahEntry.getKey(), output);
                }
            }
            if (!byNextChar.isEmpty()) {
                out.put(UCharacter.toLowerCase(locale, entry.getKey()), byNextChar);
            }
        }
        return out;
    }

    private static String simpleTextOf(TransliterationValue value) {
        if (value == null) {
            return null;
        }
        if (value.isText()) {
            return value.asText();
        }
        if (value.isObject()) {
            TransliterationValue def = value.get("def");
            if (def != null && def.isText()) {
                return def.asText();
            }
        }
        return null;
    }

    private static Map<String, String> buildSimpleOutputMap(
            Map<String, TransliterationValue> langMap, ULocale locale) {
        Map<String, String> out = new HashMap<>();
        out.put(" ", " ");
        for (Map.Entry<String, TransliterationValue> entry : langMap.entrySet()) {
            String src = UCharacter.toLowerCase(locale, entry.getKey());
            TransliterationValue rule = entry.getValue();
            String output = null;
            if (rule != null && rule.isText()) {
                output = rule.asText();
            } else if (rule != null && rule.isObject()) {
                TransliterationValue def = rule.get("def");
                if (def != null && def.isText()) {
                    output = def.asText();
                }
            }
            if (output != null && !out.containsKey(src)) {
                out.put(src, output);
            }
        }
        return out;
    }

    private static void appendRulesForChar(
            String srcChar, TransliterationValue rule,
            String prevCtx, String nextCtx, Set<String> pairedBhKeys,
            ULocale locale, StringBuilder rules, Set<String> seenLhs,
            Map<String, String> simpleOut, Map<String, Map<String, String>> ahOutputsByChar) {

        if (rule == null) {
            return;
        }
        if (rule.isText()) {
            emitRule(srcChar, rule.asText(), prevCtx, nextCtx, locale, rules, seenLhs, simpleOut, ahOutputsByChar);
            return;
        }
        if (!rule.isObject()) {
            return;
        }

        TransliterationValue bh = rule.get("bh");
        if (bh != null && bh.isObject()) {
            for (Iterator<Map.Entry<String, TransliterationValue>> it = bh.fields().entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<String, TransliterationValue> e = it.next();
                if (pairedBhKeys.contains(e.getKey())) {
                    continue;
                }
                String pCtx = e.getKey().isEmpty() ? " " : e.getKey();
                appendRulesForChar(srcChar, e.getValue(), pCtx, nextCtx, Set.of(),
                        locale, rules, seenLhs, simpleOut, ahOutputsByChar);
            }
        }

        TransliterationValue ah = rule.get("ah");
        if (ah != null && ah.isObject()) {
            for (Iterator<Map.Entry<String, TransliterationValue>> it = ah.fields().entrySet().iterator(); it.hasNext(); ) {
                Map.Entry<String, TransliterationValue> e = it.next();
                String nCtx = e.getKey().isEmpty() ? " " : e.getKey();
                appendRulesForChar(srcChar, e.getValue(), prevCtx, nCtx, Set.of(),
                        locale, rules, seenLhs, simpleOut, ahOutputsByChar);
            }
        }

        TransliterationValue def = rule.get("def");
        if (def != null) {
            appendRulesForChar(srcChar, def, prevCtx, nextCtx, Set.of(), locale, rules, seenLhs, simpleOut, ahOutputsByChar);
        }
    }

    private static void emitRule(
            String srcChar, String target,
            String prevCtx, String nextCtx,
            ULocale locale, StringBuilder rules, Set<String> seenLhs,
            Map<String, String> simpleOut, Map<String, Map<String, String>> ahOutputsByChar) {

        emitSingleRule(srcChar, target, prevCtx, nextCtx, locale, rules, seenLhs, simpleOut, ahOutputsByChar);

        // Explicit uppercase rule: ICU4J's automatic case handling is not reliable
        // for Cyrillic in rule-based transliterators, so generate uppercase explicitly.
        // Skip when the uppercase expansion is multi-codepoint (e.g. Armenian ligatures
        // like 'և' → 'ԵՎ') because those longer rules would need to precede all shorter
        // rules starting with the same first char, which would require re-ordering the
        // entire rule set. The practical impact is minimal.
        String upperSrc = UCharacter.toUpperCase(locale, srcChar);
        if (!upperSrc.equals(srcChar) && upperSrc.codePointCount(0, upperSrc.length()) == 1) {
            emitSingleRule(upperSrc, ucfirst(target), prevCtx, nextCtx, locale, rules, seenLhs, simpleOut, ahOutputsByChar);
        }
    }

    private static void emitSingleRule(
            String srcChar, String target,
            String prevCtx, String nextCtx,
            ULocale locale, StringBuilder rules, Set<String> seenLhs,
            Map<String, String> simpleOut, Map<String, Map<String, String>> ahOutputsByChar) {

        StringBuilder lhs = new StringBuilder();
        if (prevCtx != null && !prevCtx.isEmpty()) {
            lhs.append(lookbehindPattern(prevCtx, locale, simpleOut, srcChar, ahOutputsByChar)).append(" { ");
        }
        lhs.append(ruleEscape(srcChar));
        if (nextCtx != null && !nextCtx.isEmpty()) {
            lhs.append(" } ").append(lookaheadPattern(nextCtx, locale));
        }

        String lhsStr = lhs.toString();
        if (!seenLhs.add(lhsStr)) {
            return;
        }

        StringBuilder rule = new StringBuilder(lhsStr);
        rule.append(" > ");
        if (!target.isEmpty()) {
            rule.append(ruleEscape(target));
        }
        rule.append(" ;\n");
        rules.append(rule);
    }

    private static String ucfirst(String s) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        int firstCp = s.codePointAt(0);
        int upperCp = UCharacter.toUpperCase(firstCp);
        String rest = s.substring(Character.charCount(firstCp));
        return new String(Character.toChars(upperCp)) + rest;
    }

    private static String lookbehindPattern(
            String ctx, ULocale locale, Map<String, String> simpleOut,
            String currentSrcChar, Map<String, Map<String, String>> ahOutputsByChar) {
        // ICU evaluates rules left-to-right, so lookbehind sees text that may already be
        // transliterated. We therefore map source context through the simple output map first.
        if (ctx.equals(" ")) {
            return WORD_BOUNDARY_PATTERN;
        }
        String lower = UCharacter.toLowerCase(locale, ctx);

        Set<String> lastChars = new LinkedHashSet<>();
        String translated = simpleOut.get(lower);
        if (translated != null && !translated.isEmpty()) {
            lastChars.add(translated.substring(translated.length() - 1));
        }
        // The preceding character may itself have an 'ah' override specific to the character we
        // are currently defining a rule for (e.g. Armenian ո before ււ outputs 'u' instead of its
        // usual 'o'). Since the real Lua module's bh check always targets the ORIGINAL preceding
        // character regardless of which of its own rules actually fired, accept either of its
        // possible outputs here rather than only its plain 'def' output.
        Map<String, String> ahOutputs = ahOutputsByChar.get(lower);
        if (ahOutputs != null) {
            String chained = ahOutputs.get(currentSrcChar);
            if (chained != null && !chained.isEmpty()) {
                lastChars.add(chained.substring(chained.length() - 1));
            }
        }

        if (lastChars.isEmpty()) {
            return caseExpandedPattern(ctx, locale);
        }
        if (lastChars.size() == 1) {
            return caseExpandedPattern(lastChars.iterator().next(), ULocale.ENGLISH);
        }
        return caseExpandedSetPattern(lastChars, ULocale.ENGLISH);
    }

    private static String lookaheadPattern(String ctx, ULocale locale) {
        // Lookahead still sees original source characters, so no source->target mapping is needed.
        if (ctx.equals(" ")) {
            return WORD_BOUNDARY_PATTERN;
        }
        return caseExpandedPattern(ctx, locale);
    }

    private static String caseExpandedPattern(String ch, ULocale locale) {
        String upper = UCharacter.toUpperCase(locale, ch);
        if (ch.equals(upper)) {
            return ruleEscape(ch);
        }
        return "[" + setEscape(ch) + setEscape(upper) + "]";
    }

    private static String caseExpandedSetPattern(Set<String> chars, ULocale locale) {
        StringBuilder sb = new StringBuilder("[");
        for (String ch : chars) {
            sb.append(setEscape(ch));
            String upper = UCharacter.toUpperCase(locale, ch);
            if (!ch.equals(upper)) {
                sb.append(setEscape(upper));
            }
        }
        sb.append("]");
        return sb.toString();
    }

    static String ruleEscape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (cp < 128 && RULE_METACHARACTERS.indexOf((char) cp) >= 0) {
                if (cp == '\'') {
                    sb.append("''");
                } else {
                    sb.append('\'').appendCodePoint(cp).append('\'');
                }
            } else {
                sb.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
        }
        return sb.toString();
    }

    private static String setEscape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (cp < 128 && SET_METACHARACTERS.indexOf((char) cp) >= 0) {
                sb.append('\\').appendCodePoint(cp);
            } else {
                sb.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
        }
        return sb.toString();
    }
}
