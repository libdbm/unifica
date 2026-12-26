package com.libdbm.ugf.grammar;

import java.util.*;

/**
 * An immutable unification grammar with rules, imports, and metadata.
 *
 * <p>Use {@link Builder} to create instances:
 *
 * <pre>{@code
 * Grammar grammar = Grammar.builder()
 *     .start("document")
 *     .add(rule1)
 *     .add(rule2)
 *     .build();
 * }</pre>
 *
 * @param rules map of symbol name to list of rules
 * @param imports list of import declarations
 * @param module module info
 * @param start start symbol
 * @param skips lexical categories discarded between tokens ({@code skip A, B;}, S-L4)
 * @param whitespace the pattern skipped between tokens ({@code whitespace ...;}, S-L4): {@code
 *     null} for the default {@code \s+}, empty for none
 * @param declarations every rule in declaration order (S-I1), which {@code rules} keeps only within
 *     each symbol
 */
public record Grammar(
    Map<String, List<GrammarRule>> rules,
    List<ImportDeclaration> imports,
    ModuleInfo module,
    String start,
    Set<String> skips,
    String whitespace,
    List<GrammarRule> declarations) {

  /**
   * Compact canonical constructor for defensive copying. Copies each production list and keeps
   * symbols in declaration order.
   */
  public Grammar {
    final var copied = new LinkedHashMap<String, List<GrammarRule>>();
    rules.forEach((symbol, productions) -> copied.put(symbol, List.copyOf(productions)));
    rules = Collections.unmodifiableMap(new LinkedHashMap<>(copied));
    imports = List.copyOf(imports);
    module = module == null ? ModuleInfo.anonymous() : module;
    skips = Set.copyOf(skips);
    declarations = List.copyOf(declarations);
    copied.values().removeIf(List::isEmpty);
    if (!copied.equals(index(declarations))) {
      throw new IllegalArgumentException("the declarations are not the rules of the grammar");
    }
  }

  /** A grammar whose declaration order is that of {@code rules}, symbol by symbol. */
  public Grammar(
      final Map<String, List<GrammarRule>> rules,
      final List<ImportDeclaration> imports,
      final ModuleInfo module,
      final String start,
      final Set<String> skips,
      final String whitespace) {
    this(
        rules,
        imports,
        module,
        start,
        skips,
        whitespace,
        rules.values().stream().flatMap(List::stream).toList());
  }

  /** The rules of each symbol, with symbols in the order of their first rules. */
  private static Map<String, List<GrammarRule>> index(final List<GrammarRule> declarations) {
    final var rules = new LinkedHashMap<String, List<GrammarRule>>();
    for (final var rule : declarations) {
      rules.computeIfAbsent(rule.lhs().symbol(), symbol -> new ArrayList<>()).add(rule);
    }
    return rules;
  }

  /** A grammar that skips nothing but the default whitespace. */
  public Grammar(
      final Map<String, List<GrammarRule>> rules,
      final List<ImportDeclaration> imports,
      final ModuleInfo module,
      final String start) {
    this(rules, imports, module, start, Set.of(), null);
  }

  /** Create a new builder. */
  public static Builder builder() {
    return new Builder();
  }

  /** Create a builder pre-populated from this grammar. */
  public Builder toBuilder() {
    return Builder.from(this);
  }

  /** Get rules for a specific left-hand-side symbol. */
  public List<GrammarRule> rulesFor(final String lhs) {
    return rules.getOrDefault(lhs, List.of());
  }

  /** Check if rules exist for the given symbol. */
  public boolean hasRulesFor(final String symbol) {
    return rules.containsKey(symbol);
  }

  /** Get all nonterminal symbols in the grammar. */
  public List<String> nonterminals() {
    return List.copyOf(rules.keySet());
  }

  /**
   * Builder for creating Grammar instances.
   *
   * <p>Rules are stored in insertion order, ensuring deterministic behavior when inferring the
   * start symbol from the first rule.
   */
  public static final class Builder {

    private final List<GrammarRule> declarations = new ArrayList<>();
    private final List<ImportDeclaration> imports = new ArrayList<>();
    private final Set<String> skips = new LinkedHashSet<>();
    private ModuleInfo module = ModuleInfo.anonymous();
    private String start = null;
    private String whitespace = null;

    /**
     * Create a builder pre-populated from an existing Grammar. Useful for creating modified copies.
     */
    public static Builder from(final Grammar g) {
      final var builder = new Builder();
      g.declarations().forEach(builder::add);
      for (final var imp : g.imports()) {
        builder.addImport(imp);
      }
      builder.module(g.module());
      if (g.start() != null) {
        builder.start(g.start());
      }
      g.skips().forEach(builder::skip);
      builder.whitespace(g.whitespace());
      return builder;
    }

    /** Add a grammar rule. */
    public Builder add(final GrammarRule rule) {
      declarations.add(rule);
      return this;
    }

    /** Add an import declaration. */
    public Builder addImport(final ImportDeclaration decl) {
      imports.add(decl);
      return this;
    }

    /** Set the module info. */
    public Builder module(final ModuleInfo info) {
      this.module = info;
      return this;
    }

    /** Declare a lexical category that is matched and discarded between tokens. */
    public Builder skip(final String category) {
      skips.add(category);
      return this;
    }

    /** Set the pattern skipped between tokens: {@code null} for the default, empty for none. */
    public Builder whitespace(final String pattern) {
      this.whitespace = pattern;
      return this;
    }

    /** Set the start symbol explicitly. */
    public Builder start(final String symbol) {
      this.start = symbol;
      return this;
    }

    /** Build the Grammar instance. */
    public Grammar build() {
      final var effective =
          start != null
              ? start
              : (!declarations.isEmpty() ? declarations.getFirst().lhs().symbol() : "document");
      return new Grammar(
          index(declarations), imports, module, effective, skips, whitespace, declarations);
    }

    /**
     * Validate the grammar using GrammarLinter before building.
     *
     * @return the linting report containing any issues found
     */
    public GrammarLinter.LintReport validate() {
      final var temp = build();
      return new GrammarLinter().lint(temp);
    }

    /**
     * Build the grammar, throwing if validation fails with errors.
     *
     * @return the Grammar instance
     * @throws IllegalStateException if validation finds errors
     */
    public Grammar validated() {
      final var grammar = build();
      final var report = new GrammarLinter().lint(grammar);
      if (report.hasErrors()) {
        throw new IllegalStateException("Grammar validation failed:\n" + report.format());
      }
      return grammar;
    }
  }
}
