package com.jide.app.inline;

public final class InlineCompletionPrompt {
    // 为服务方的 FIM 分隔符预留，与提交文本分开计算。
    // Allow for the provider's FIM delimiters, separately from the submitted text.
    private static final int FIM_OVERHEAD = 8;
    private static final String START = "/* JIDE FIM rules. Output only the missing text.\n";
    private static final String REFERENCE = "\nReference evidence (partial; input budget may omit facts, never assume missing declarations or APIs are absent):\n";
    private static final String END = "\n*/\n";
    public final String prefix, suffix;
    public final int inputUnits;

    private InlineCompletionPrompt(String prefix, String suffix) {
        this.prefix = prefix; this.suffix = suffix;
        inputUnits = cost(prefix) + cost(suffix) + FIM_OVERHEAD;
    }

    public static InlineCompletionPrompt build(InlineCompletionConfig config, String prefix,
            String suffix, String instructions, String reference) {
        String rules = START + safe(instructions) + REFERENCE;
        int fixed = cost(rules) + cost(InlineCompletionEvidence.DECLARATIONS)
                + cost(InlineCompletionEvidence.CONFLICTS) + cost(END) + FIM_OVERHEAD;
        if (fixed > config.maxInputTokens)
            throw new IllegalArgumentException("Inline completion rules exceed the input budget");
        int available = config.maxInputTokens - fixed;
        int wantedPrefix = cost(prefix), wantedSuffix = cost(suffix);
        // 即使类中声明很多，也保留附近的源码。
        // Keep nearby source even when a class has many declarations.
        // 冲突项获得第一份证据额度；可选示例不能挤掉声明约束。
        // Conflicts get the first allowance; examples cannot displace declaration restrictions.
        int localReserve = Math.min(wantedPrefix + wantedSuffix, Math.min(512, available / 2));
        Evidence evidence = new Evidence(safe(reference), available - localReserve);
        String header = rules + evidence.facts + evidence.examples
                + InlineCompletionEvidence.DECLARATIONS + evidence.declarations
                + InlineCompletionEvidence.CONFLICTS + evidence.conflicts + END;
        available = config.maxInputTokens - cost(header) - FIM_OVERHEAD;
        int suffixBudget = Math.min(wantedSuffix, available / 4);
        int prefixBudget = Math.min(wantedPrefix, available - suffixBudget);
        suffixBudget = Math.min(wantedSuffix, available - prefixBudget);
        InlineCompletionContext before = InlineCompletionContext.extract(prefix, prefix.length(), prefixBudget, 0);
        InlineCompletionContext after = InlineCompletionContext.extract(suffix, 0, 0, suffixBudget);
        InlineCompletionPrompt result = new InlineCompletionPrompt(header + before.prefix, after.suffix);
        if (result.inputUnits > config.maxInputTokens)
            throw new IllegalArgumentException("Inline completion input exceeds the budget");
        return result;
    }

    private static int cost(String text) { return InlineCompletionContext.approximateTokens(text); }
    private static String safe(String text) { return text == null ? "" : text.replace("*/", "* /"); }

    private static final class Evidence {
        final String facts, examples, declarations, conflicts;
        int remaining;

        Evidence(String reference, int budget) {
            remaining = budget;
            int open = reference.indexOf(InlineCompletionEvidence.OPEN_FILE);
            String example = open < 0 ? "" : reference.substring(open);
            String compiler = open < 0 ? reference : reference.substring(0, open);
            int declaration = compiler.indexOf(InlineCompletionEvidence.DECLARATIONS);
            int conflict = compiler.indexOf(InlineCompletionEvidence.CONFLICTS);
            int endFacts = declaration < 0 ? (conflict < 0 ? compiler.length() : conflict) : declaration;
            // 整条事实行才被选中；绝不通过截断来制造签名。
            // Entire fact lines are selected; never manufacture a signature by cutting it.
            conflicts = lines(conflict < 0 ? "" : compiler.substring(conflict + InlineCompletionEvidence.CONFLICTS.length()));
            declarations = lines(declaration < 0 ? "" : compiler.substring(
                    declaration + InlineCompletionEvidence.DECLARATIONS.length(), conflict < 0 ? compiler.length() : conflict));
            facts = lines(compiler.substring(0, endFacts));
            // 源码摘录连同其来源和边界标签一起保留。
            // Keep source excerpts together with their origin and boundary label.
            examples = excerpts(example);
        }

        private String excerpts(String text) {
            StringBuilder result = new StringBuilder();
            for (int start = 0; start < text.length();) {
                int next = text.indexOf("\n" + InlineCompletionEvidence.OPEN_FILE, start + 1);
                int end = next < 0 ? text.length() : next + 1;
                String record = text.substring(start, end);
                int units = cost(record);
                if (units <= remaining) { result.append(record); remaining -= units; }
                start = end;
            }
            return result.toString();
        }

        private String lines(String text) {
            StringBuilder result = new StringBuilder();
            for (String line : text.split("\n")) {
                if (line.isEmpty()) continue;
                String record = line + '\n';
                int units = cost(record);
                if (units <= remaining) { result.append(record); remaining -= units; }
            }
            return result.toString();
        }
    }
}
