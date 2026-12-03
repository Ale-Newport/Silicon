package io.github.alenewport.silicon.app;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fxmisc.richtext.model.StyleSpans;
import org.fxmisc.richtext.model.StyleSpansBuilder;

/**
 * Regex syntax highlighting for the code workspace. Each language maps tokens to the CSS classes
 * {@code comment string asmlabel directive keyword register number} (colours in silicon.css).
 */
final class Highlighter {
    private static final String[] GROUPS = {"comment", "string", "asmlabel", "directive", "keyword", "register", "number"};

    private static final String NUMBER = "\\b(?:0[xX][0-9a-fA-F_]+|0[bB][01_]+|0[oO][0-7_]+|[0-9][0-9_]*)\\b";
    /** The first word of a line (an assembly mnemonic). */
    private static final String MNEMONIC = "(?<=^[ \\t]{0,40})[A-Za-z][A-Za-z0-9.]*\\b(?!:)";

    private static final Pattern RISCV = compile(
            "#[^\n]*|/\\*(?s:.*?)(?:\\*/|\\z)",
            "\"(?:[^\"\\\\\n]|\\\\.)*\"|'(?:[^'\\\\\n]|\\\\.)'",
            "^[ \\t]*[A-Za-z_.$][\\w.$]*:|^[ \\t]*\\d+:",
            "\\.[A-Za-z_]\\w*|%(?:hi|lo|pcrel_hi|pcrel_lo)\\b",
            MNEMONIC,
            "\\b(?:x(?:[12]?[0-9]|3[01])|zero|ra|sp|gp|tp|fp|t[0-6]|s(?:1[01]|[0-9])|a[0-7])\\b",
            NUMBER);

    private static final Pattern ISA = compile(
            ";[^\n]*|//[^\n]*",
            "\"(?:[^\"\\\\\n]|\\\\.)*\"|'(?:[^'\\\\\n]|\\\\.)'",
            "^[ \\t]*[A-Za-z_]\\w*:",
            "\\.[A-Za-z_]\\w*",
            MNEMONIC,
            "\\b[rR][0-9]+\\b",
            "#?" + NUMBER);

    private static final Pattern SILICONC = compile(
            "//[^\n]*|/\\*(?s:.*?)(?:\\*/|\\z)",
            "\"(?:[^\"\\\\\n]|\\\\.)*\"|'(?:[^'\\\\\n]|\\\\.)*'",
            null,
            null,
            "\\b(?:int|uint|char|byte|bool|void|struct|const|volatile|extern|typedef|sizeof|return|if|else|while|do|for|break|continue|switch|case|default|true|false|null|asm|va_start)\\b",
            null,
            NUMBER + "[uU]?");

    private static final Pattern VERILOG = compile(
            "//[^\n]*|/\\*(?s:.*?)(?:\\*/|\\z)",
            "\"(?:[^\"\\\\\n]|\\\\.)*\"",
            null,
            "\\$[A-Za-z_]\\w*|`[A-Za-z_]\\w*",
            "\\b(?:module|endmodule|input|output|inout|wire|reg|integer|signed|parameter|localparam|assign|always|initial|begin|end|if|else|case|casez|casex|endcase|default|for|while|repeat|forever|posedge|negedge|or|and|nand|nor|xor|xnor|not|buf|bufif0|bufif1|wait)\\b",
            null,
            "(?:\\d+)?'[sS]?[bBoOdDhH][0-9a-fA-FxXzZ?_]+|" + NUMBER);

    private Highlighter() { }

    private static Pattern compile(String... alternatives) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < GROUPS.length; i++) {
            if (!sb.isEmpty()) sb.append('|');
            // A language without this kind of token gets a group that never matches.
            sb.append("(?<").append(GROUPS[i]).append('>').append(alternatives[i] == null ? "(?!)" : alternatives[i]).append(')');
        }
        return Pattern.compile(sb.toString(), Pattern.MULTILINE);
    }

    private static Pattern pattern(SourceLang lang) {
        return switch (lang) {
            case RISCV_ASM -> RISCV;
            case ISA_ASM -> ISA;
            case SILICONC -> SILICONC;
            case VERILOG -> VERILOG;
        };
    }

    /** Style classes for every character of {@code text}. */
    static StyleSpans<Collection<String>> spans(SourceLang lang, String text) {
        Matcher m = pattern(lang).matcher(text);
        StyleSpansBuilder<Collection<String>> b = new StyleSpansBuilder<>();
        int last = 0;
        while (m.find()) {
            if (m.end() == m.start()) continue;
            String cls = GROUPS[0];
            for (String g : GROUPS)
                if (m.group(g) != null) {
                    cls = g;
                    break;
                }
            b.add(Collections.emptyList(), m.start() - last);
            b.add(List.of(cls), m.end() - m.start());
            last = m.end();
        }
        b.add(Collections.emptyList(), text.length() - last);
        return b.create();
    }
}
