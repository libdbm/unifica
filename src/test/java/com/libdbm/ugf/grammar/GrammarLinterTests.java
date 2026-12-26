package com.libdbm.ugf.grammar;

import static org.junit.jupiter.api.Assertions.*;

import com.libdbm.ugf.constraints.Expression;
import com.libdbm.ugf.constraints.Predicates;
import com.libdbm.ugf.features.StringConstant;
import com.libdbm.ugf.features.Variable;
import com.libdbm.ugf.grammar.loader.UnificationGrammarParserFactory;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Tests for GrammarLinter to ensure proper detection of: - Unreachable rules - Duplicate lexical
 * entries - Unbound labels in constraints - Undefined nonterminals
 */
final class GrammarLinterTests {

  /** Helper to build a grammar from a start symbol and rules. */
  private static Grammar grammar(final String start, final GrammarRule... rules) {
    final var builder = Grammar.builder().start(start);
    for (final var rule : rules) {
      builder.add(rule);
    }
    return builder.build();
  }

  private static List<GrammarLinter.LintIssue> issues(
      final GrammarLinter linter, final String source, final String title) {
    final var grammar = UnificationGrammarParserFactory.unvalidated(source).orElseThrow();
    return linter.lint(grammar).issues().stream()
        .filter(issue -> issue.title().equals(title))
        .toList();
  }

  @Test
  void test_no_issues_with_valid_grammar() {
    final Grammar grammar =
        grammar(
            "S",
            new GrammarRule(
                new GrammarRule.LHS("S"),
                List.of(new RuleElement.Terminal("hello", null)),
                List.of()));

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertFalse(report.hasErrors());
    assertFalse(report.hasWarnings());
    assertTrue(report.issues().isEmpty());
  }

  @Test
  void test_detects_unreachable_rule() {
    final Grammar grammar =
        grammar(
            "S",
            // S -> "hello"
            new GrammarRule(
                new GrammarRule.LHS("S"),
                List.of(new RuleElement.Terminal("hello", null)),
                List.of()),
            // Unreachable non-lexical rule: X -> Y "world"
            new GrammarRule(
                new GrammarRule.LHS("X"),
                List.of(new RuleElement.Nonterminal("Y"), new RuleElement.Terminal("world", null)),
                List.of()),
            // Y -> "test"
            new GrammarRule(
                new GrammarRule.LHS("Y"),
                List.of(new RuleElement.Terminal("test", null)),
                List.of()));

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertTrue(report.hasWarnings());
    assertEquals(1, report.warnings().size());

    final var warning = report.warnings().get(0);
    assertEquals("Unreachable rule", warning.title());
    assertTrue(warning.message().contains("X"));
  }

  @Test
  void test_reachability_through_nonterminals() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> NP VP
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(new RuleElement.Nonterminal("NP"), new RuleElement.Nonterminal("VP")),
                    List.of()))
            // NP -> "the" N
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("NP"),
                    List.of(
                        new RuleElement.Terminal("the", null), new RuleElement.Nonterminal("N")),
                    List.of()))
            // N -> "dog"
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("N"),
                    List.of(new RuleElement.Terminal("dog", null)),
                    List.of()))
            // VP -> "barks"
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("VP"),
                    List.of(new RuleElement.Terminal("barks", null)),
                    List.of()))
            // Unreachable non-lexical: X -> Z "test"
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("X"),
                    List.of(
                        new RuleElement.Nonterminal("Z"), new RuleElement.Terminal("test", null)),
                    List.of()))
            // Z -> "z"
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("Z"),
                    List.of(new RuleElement.Terminal("z", null)),
                    List.of()))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertTrue(report.hasWarnings());
    assertEquals(1, report.warnings().size());

    final var warning = report.warnings().getFirst();
    assertTrue(warning.message().contains("X"));
  }

  @Test
  void test_duplicate_lexical_entries() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> T1 | T2
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(new RuleElement.Nonterminal("T1")),
                    List.of()))
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(new RuleElement.Nonterminal("T2")),
                    List.of()))
            // T1 -> "hello" (lexical)
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("T1"),
                    List.of(new RuleElement.Terminal("hello", null)),
                    List.of()))
            // T2 -> "hello" (duplicate lexical)
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("T2"),
                    List.of(new RuleElement.Terminal("hello", null)),
                    List.of()))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    final var information =
        report.issues().stream()
            .filter(i -> i.severity() == GrammarLinter.LintIssue.Severity.INFO)
            .toList();

    assertEquals(1, information.size());
    assertTrue(information.getFirst().message().contains("'hello'"));
    assertTrue(information.getFirst().message().contains("T1"));
    assertTrue(information.getFirst().message().contains("T2"));
  }

  @Test
  void test_duplicate_regex_lexical_entries() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> NUM1 | NUM2
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(new RuleElement.Nonterminal("NUM1")),
                    List.of()))
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(new RuleElement.Nonterminal("NUM2")),
                    List.of()))
            // NUM1 -> /[0-9]+/
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("NUM1"),
                    List.of(new RuleElement.Regex("[0-9]+", null)),
                    List.of()))
            // NUM2 -> /[0-9]+/ (duplicate)
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("NUM2"),
                    List.of(new RuleElement.Regex("[0-9]+", null)),
                    List.of()))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    final var information =
        report.issues().stream()
            .filter(i -> i.severity() == GrammarLinter.LintIssue.Severity.INFO)
            .toList();

    assertEquals(1, information.size());
    assertTrue(information.getFirst().message().contains("/[0-9]+/"));
  }

  @Test
  void test_detects_unbound_label_in_constraint() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> NP:np VP
            // Expression references "unbound" which doesn't appear anywhere
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(
                        new RuleElement.Nonterminal("NP", "np"), new RuleElement.Nonterminal("VP")),
                    List.of(
                        new Expression.Call(
                            "agree", List.of(Variable.of("np"), Variable.of("unbound"))))))
            // Define NP and VP
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("NP"),
                    List.of(new RuleElement.Terminal("dog", null)),
                    List.of()))
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("VP"),
                    List.of(new RuleElement.Terminal("barks", null)),
                    List.of()))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertTrue(report.hasErrors());
    assertEquals(1, report.errors().size());

    final var error = report.errors().getFirst();
    assertEquals("Unbound label in constraint", error.title());
    assertTrue(error.message().contains("unbound"));
  }

  @Test
  void test_constraint_with_bound_labels() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> NP:np VP:vp
            // Constraint: np.num = vp.num (both bound)
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(
                        new RuleElement.Nonterminal("NP", "np"),
                        new RuleElement.Nonterminal("VP", "vp")),
                    List.of(
                        new Expression.Call(
                            "agree", List.of(Variable.of("np"), Variable.of("vp"))))))
            // NP -> "dog"
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("NP"),
                    List.of(new RuleElement.Terminal("dog", null)),
                    List.of()))
            // VP -> "barks"
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("VP"),
                    List.of(new RuleElement.Terminal("barks", null)),
                    List.of()))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertFalse(report.hasErrors());
  }

  @Test
  void test_detects_undefined_nonterminal() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> UndefinedSymbol
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(new RuleElement.Nonterminal("UndefinedSymbol")),
                    List.of()))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertTrue(report.hasErrors());
    assertEquals(1, report.errors().size());

    final var error = report.errors().getFirst();
    assertEquals("Undefined nonterminal", error.title());
    assertTrue(error.message().contains("UndefinedSymbol"));
  }

  @Test
  void test_undefined_nonterminal_in_alternation() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> (A | UndefinedB)
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(
                        new RuleElement.Alternation(
                            List.of(
                                new RuleElement.Nonterminal("A"),
                                new RuleElement.Nonterminal("UndefinedB")))),
                    List.of()))
            // A -> "hello"
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("A"),
                    List.of(new RuleElement.Terminal("hello", null)),
                    List.of()))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertTrue(report.hasErrors());
    final var errors = report.errors();
    assertTrue(errors.stream().anyMatch(e -> e.message().contains("UndefinedB")));
  }

  @Test
  void test_undefined_nonterminal_in_repetition() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> UndefinedX*
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(
                        new RuleElement.Repetition(
                            new RuleElement.Nonterminal("UndefinedX"),
                            RuleElement.Quantifier.ZERO_OR_MORE)),
                    List.of()))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertTrue(report.hasErrors());
    assertTrue(report.errors().stream().anyMatch(e -> e.message().contains("UndefinedX")));
  }

  @Test
  void test_complex_constraint_with_multiple_variables() {
    // S -> A:a B:b C:c
    // Constraint: (a = b) AND (b = c) AND (a = unbound)
    final var andConstraint =
        new Expression.And(
            List.of(
                new Expression.Call("agree", List.of(Variable.of("a"), Variable.of("b"))),
                new Expression.Call("agree", List.of(Variable.of("b"), Variable.of("c"))),
                new Expression.Call(
                    "agree", List.of(Variable.of("a"), Variable.of("unbound"))) // unbound!
                ));

    final Grammar grammar =
        Grammar.builder()
            .start("S")
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(
                        new RuleElement.Nonterminal("A", "a"),
                        new RuleElement.Nonterminal("B", "b"),
                        new RuleElement.Nonterminal("C", "c")),
                    List.of(andConstraint)))
            // Define A, B, C
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("A"),
                    List.of(new RuleElement.Terminal("a", null)),
                    List.of()))
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("B"),
                    List.of(new RuleElement.Terminal("b", null)),
                    List.of()))
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("C"),
                    List.of(new RuleElement.Terminal("c", null)),
                    List.of()))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertTrue(report.hasErrors());
    assertTrue(report.errors().stream().anyMatch(e -> e.message().contains("unbound")));
  }

  /** S-F5: a variable written on {TOKEN} is bound by unification, so a constraint may use it. */
  @Test
  void test_token_features_bind_variables() {
    final var source = "start S; S --> {TOKEN}{num: $N} where is_bound($N);";

    assertTrue(issues(new GrammarLinter(), source, "Unbound label in constraint").isEmpty());
  }

  @Test
  void test_labeled_terminals_are_valid_in_constraints() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> "the":determinant N:n
            // Constraint: determinant (just referencing the labeled terminal)
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(
                        new RuleElement.Terminal("the", "determinant"),
                        new RuleElement.Nonterminal("N", "n")),
                    List.of(new Expression.Call("terminal", List.of(Variable.of("determinant"))))))
            // N -> "dog"
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("N"),
                    List.of(new RuleElement.Terminal("dog", null)),
                    List.of()))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertFalse(report.hasErrors());
  }

  @Test
  void test_labeled_regex_are_valid_in_constraints() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> /[0-9]+/:num
            // Expression referencing num
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(new RuleElement.Regex("[0-9]+", "num")),
                    List.of(new Expression.Call("regex", List.of(Variable.of("num"))))))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertFalse(report.hasErrors());
  }

  @Test
  void test_lint_report_formatting() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> "hello"
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(new RuleElement.Terminal("hello", null)),
                    List.of()))
            // Unreachable
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("X"),
                    List.of(new RuleElement.Terminal("world", null)),
                    List.of()))
            // Undefined nonterminal
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("Y"),
                    List.of(new RuleElement.Nonterminal("Undef")),
                    List.of()))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    final String formatted = report.format();

    assertNotNull(formatted);
    assertTrue(formatted.contains("Grammar Linting Report"));
    assertTrue(formatted.contains("ERRORS"));
    assertTrue(formatted.contains("WARNINGS"));
    assertTrue(formatted.contains("[ERROR]"));
    assertTrue(formatted.contains("[WARN]"));
  }

  @Test
  void test_empty_grammar_lint() {
    final Grammar grammar = Grammar.builder().build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertFalse(report.hasErrors());
    assertFalse(report.hasWarnings());
    assertTrue(report.issues().isEmpty());
  }

  @Test
  void test_lhs_symbol_is_implicitly_bound() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> "hello"
            // Constraint: S (references LHS symbol itself)
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(new RuleElement.Terminal("hello", null)),
                    List.of(new Expression.Call("lhs", List.of(Variable.of("S"))))))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertFalse(report.hasErrors());
  }

  // ========== State Validation Tests ==========

  @Test
  void test_nonterminal_name_is_not_bound() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> NP VP
            // Constraint: NP.num = VP.num (names a nonterminal, which only a label binds)
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(new RuleElement.Nonterminal("NP"), new RuleElement.Nonterminal("VP")),
                    List.of(
                        new Expression.Call(
                            "agree", List.of(Variable.of("NP"), Variable.of("VP"))))))
            // NP -> "dog"
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("NP"),
                    List.of(new RuleElement.Terminal("dog", null)),
                    List.of()))
            // VP -> "barks"
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("VP"),
                    List.of(new RuleElement.Terminal("barks", null)),
                    List.of()))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertTrue(report.hasErrors());
  }

  @Test
  void test_detects_state_transition_on_non_lexical_rule() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> NP VP with state transition on terminal inside non-lexical rule (invalid)
            // This simulates a non-lexical rule with a terminal that has a transition
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(new RuleElement.Terminal("prefix"), new RuleElement.Nonterminal("NP")),
                    List.of(),
                    GrammarRule.Kind.SYNTACTIC,
                    0,
                    "COMPLETED"))
            // NP -> "the"
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("NP"),
                    List.of(new RuleElement.Terminal("the", null)),
                    List.of()))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertTrue(report.hasErrors());
    assertTrue(
        report.errors().stream()
            .anyMatch(e -> e.title().contains("State transition on non-lexical")));
  }

  @Test
  void test_allows_state_transition_on_lexical_rule() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> TOKEN
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(new RuleElement.Nonterminal("TOKEN")),
                    List.of()))
            // TOKEN -> "hello" ==> CONTENT (valid: lexical)
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("TOKEN"),
                    List.of(new RuleElement.Terminal("hello")),
                    List.of(),
                    GrammarRule.Kind.LEXICAL,
                    0,
                    "CONTENT"))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertFalse(report.hasErrors());
  }

  @Test
  void test_allows_state_predicate_on_lexical_rule() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> TAG
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(new RuleElement.Nonterminal("TAG")),
                    List.of()))
            // TAG -> "<" where in_state("CONTENT") (valid: lexical)
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("TAG"),
                    List.of(new RuleElement.Terminal("<", null)),
                    List.of(
                        new Expression.Call("in_state", List.of(StringConstant.of("CONTENT"))))))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertFalse(report.hasErrors());
  }

  @Test
  void test_detects_state_annotation_in_non_lexical_rule() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> {STATE} NP VP (invalid: non-lexical with state annotation)
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(
                        new RuleElement.StateAnnotation("STATE"),
                        new RuleElement.Nonterminal("NP"),
                        new RuleElement.Nonterminal("VP")),
                    List.of()))
            // NP -> "the"
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("NP"),
                    List.of(new RuleElement.Terminal("the", null)),
                    List.of()))
            // VP -> "runs"
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("VP"),
                    List.of(new RuleElement.Terminal("runs", null)),
                    List.of()))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertTrue(report.hasErrors());
    assertTrue(
        report.errors().stream()
            .anyMatch(e -> e.title().contains("State annotation in non-lexical")));
  }

  @Test
  void test_feature_variables_are_bound_in_constraints() {
    final var linter = new GrammarLinter();
    final var title = "Unbound label in constraint";

    assertTrue(
        issues(
                linter,
                "start S; S --> N{num: $X} V{num: $Y} where equals($X, $Y); N --> 'n'; V --> 'v';",
                title)
            .isEmpty());
    assertTrue(
        issues(linter, "start S; S{n: $Z} --> N where is_bound($Z); N --> 'n';", title).isEmpty());
    assertTrue(
        issues(linter, "start S; S --> (N{m: {k: $W}})? where is_bound($W); N --> 'n';", title)
            .isEmpty());
    assertEquals(
        1,
        issues(linter, "start S; S --> N{num: $X} where is_bound($Q); N --> 'n';", title).size());
    // A variable is named with its '$' in a constraint; a bare name is a label or symbol
    assertEquals(
        1, issues(linter, "start S; S --> N{num: $X} where is_bound(X); N --> 'n';", title).size());
  }

  @Test
  void test_lexical_predicates_allowed_in_syntactic_rule() {
    final var grammar =
        UnificationGrammarParserFactory.unvalidated(
                "start S; S --> A B where in_state('DEFAULT'), at_char_position('0'); A --> 'a'; B --> 'b';")
            .orElseThrow();

    assertTrue(new GrammarLinter().lint(grammar).issues().isEmpty());
  }

  /** S-P3: lexical rules whose ties only declaration order can break are reported. */
  @Test
  void test_warns_lexical_tie_by_declaration_order() {
    final var linter = new GrammarLinter();
    final var title = "Lexical tie broken by declaration order";
    final var start = "start S; S --> {TOKEN}; ";

    for (final var tied :
        List.of(
            "W{k: b} --> 'a'; W{k: a} --> 'a';",
            "W{k: b} --> [a-z]+; W{k: a} --> [a-z]+;",
            "W{k: b} --> {X} 'a'; W{k: a} --> 'a';",
            "W{k: b} --> {X} 'a' ==> Y; W{k: a} --> {X} 'a' ==> Y;")) {
      final var warnings = issues(linter, start + tied, title);
      assertEquals(1, warnings.size(), tied);
      assertEquals(GrammarLinter.LintIssue.Severity.WARNING, warnings.getFirst().severity(), tied);
      assertTrue(warnings.getFirst().message().contains("'W'"), tied);
    }
    for (final var separate :
        List.of(
            "B{k: b} --> 'a'; A{k: a} --> 'a';",
            "W{k: a} --> 'a'; W{k: a} --> 'a';",
            "W{k: b} --> 'a' ==> X; W{k: a} --> 'a' ==> Y;",
            "W{k: b} --> {X} 'a'; W{k: a} --> {Y} 'a';",
            "W{k: b} --> 'a'; W{k: a} --> 'b';")) {
      assertTrue(issues(linter, start + separate, title).isEmpty(), separate);
    }
  }

  @Test
  void test_warns_before_in_lexical_rule() {
    final var linter = new GrammarLinter();
    final var title = "before in lexical rule";

    final var warnings =
        issues(linter, "start S; S --> A B; A --> 'a' where before('B'); B --> 'b';", title);
    assertEquals(1, warnings.size());
    assertEquals(GrammarLinter.LintIssue.Severity.WARNING, warnings.getFirst().severity());
    assertTrue(
        issues(
                linter,
                "start S; S --> P B; P --> A where before('B'); A --> 'a'; B --> 'b';",
                title)
            .isEmpty());
  }

  @Test
  void test_undefined_nonterminal_in_group() {
    final var linter = new GrammarLinter();
    final var errors = issues(linter, "start S; S --> ('a' Missing) 'b';", "Undefined nonterminal");

    assertEquals(1, errors.size());
    assertTrue(errors.getFirst().message().contains("Missing"));
  }

  @Test
  void test_reachability_through_group() {
    final var linter = new GrammarLinter();

    assertTrue(
        issues(linter, "start S; S --> ('a' T) 'b'; T --> 'q' 'r';", "Unreachable rule").isEmpty());
  }

  @Test
  void test_detects_state_annotation_in_group() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> ({STATE} NP) (invalid: non-lexical with state annotation)
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(
                        new RuleElement.Sequence(
                            List.of(
                                new RuleElement.StateAnnotation("STATE"),
                                new RuleElement.Nonterminal("NP")))),
                    List.of()))
            // NP -> "the"
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("NP"),
                    List.of(new RuleElement.Terminal("the", null)),
                    List.of()))
            .build();

    final var report = new GrammarLinter().lint(grammar);

    assertTrue(
        report.errors().stream()
            .anyMatch(e -> e.title().contains("State annotation in non-lexical")));
  }

  @Test
  void test_allows_state_annotation_in_lexical_rule() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> TOKEN
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(new RuleElement.Nonterminal("TOKEN")),
                    List.of()))
            // TOKEN -> {STATE} "hello" (valid: lexical with state annotation)
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("TOKEN"),
                    List.of(
                        new RuleElement.StateAnnotation("STATE"),
                        new RuleElement.Terminal("hello", null)),
                    List.of()))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertFalse(report.hasErrors());
  }

  @Test
  void test_handles_alternation_of_lexicals() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> KEYWORD
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(new RuleElement.Nonterminal("KEYWORD")),
                    List.of()))
            // KEYWORD -> ("if" | "while" | "for") ==> KEYWORD_STATE (valid:
            // alternation of
            // terminals)
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("KEYWORD"),
                    List.of(
                        new RuleElement.Alternation(
                            List.of(
                                new RuleElement.Terminal("if"),
                                new RuleElement.Terminal("while"),
                                new RuleElement.Terminal("for")))),
                    List.of(),
                    GrammarRule.Kind.LEXICAL,
                    0,
                    "KEYWORD_STATE"))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertFalse(report.hasErrors());
  }

  @Test
  void test_handles_mixed_rule() {
    final Grammar grammar =
        Grammar.builder()
            .start("S")
            // S -> "if" EXPR (mixed: terminal + nonterminal, NOT lexical)
            // State transition on terminal should be flagged as error
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("S"),
                    List.of(new RuleElement.Terminal("if"), new RuleElement.Nonterminal("EXPR")),
                    List.of(),
                    GrammarRule.Kind.SYNTACTIC,
                    0,
                    "IF_STATE"))
            // EXPR -> "true"
            .add(
                new GrammarRule(
                    new GrammarRule.LHS("EXPR"),
                    List.of(new RuleElement.Terminal("true", null)),
                    List.of()))
            .build();

    final var linter = new GrammarLinter();
    final var report = linter.lint(grammar);

    assertTrue(report.hasErrors());
    assertTrue(
        report.errors().stream()
            .anyMatch(e -> e.title().contains("State transition on non-lexical")));
  }

  /** CON-12: CLEAN*'s never-true soft group gets a production cost hint. */
  @Test
  void testCostHintForUnregisteredSoftPredicate() {
    final var hints =
        issues(
            new GrammarLinter(),
            "start S; S --> A:a 'x' where bound(a):1; A --> 'y';",
            "Soft group that never holds");

    assertEquals(1, hints.size());
    assertEquals(GrammarLinter.LintIssue.Severity.INFO, hints.getFirst().severity());
    assertTrue(hints.getFirst().message().contains("@1"));
  }

  @Test
  void testNoCostHintForRegisteredPredicate() {
    final var predicates =
        Predicates.builder()
            .builtins()
            .add("bound", 1, 1, Predicates.Phase.SYNTACTIC, (environment, args) -> false)
            .build();

    assertTrue(
        issues(
                new GrammarLinter(predicates),
                "start S; S --> A:a 'x' where bound(a):1; A --> 'y';",
                "Soft group that never holds")
            .isEmpty());
  }

  /** S-C5: an inner weight inside a weighted group is reported. */
  @Test
  void testNestedWeightWarning() {
    assertEquals(
        1,
        issues(
                new GrammarLinter(),
                "start S; S --> 'a' where ((equals('a', 'a'), equals('b', 'b')):3 | equals('c', 'c')):7;",
                "Weight inside a weighted group")
            .size());
  }

  /** S-G1: a sequence of plain literals is syntactic, so an unused one is unreachable. */
  @Test
  void testUnreachableLiteralSequenceReported() {
    final var issues =
        issues(
            new GrammarLinter(), "start S; S --> 'a'; EndIf --> 'end' 'if';", "Unreachable rule");

    assertEquals(1, issues.size());
    assertEquals("EndIf", issues.getFirst().context());
  }

  /** Duplicate detection compares whole lexical patterns, not their first element. */
  @Test
  void testSharedPrefixIsNotDuplicate() {
    assertTrue(
        issues(
                new GrammarLinter(),
                "start S; S --> A | B; A --> 'x' [0-9]+; B --> 'x' [a-z]+;",
                "Duplicate lexical entry")
            .isEmpty());
  }

  /** Programmatic rules are classified by S-G1 like loaded ones. */
  @Test
  void testProgrammaticRulesClassified() {
    assertEquals(
        GrammarRule.Kind.LEXICAL,
        new GrammarRule("K", List.of(new RuleElement.Terminal("if", null))).kind());
    assertEquals(
        GrammarRule.Kind.SYNTACTIC,
        new GrammarRule(
                "E",
                List.of(
                    new RuleElement.Terminal("end", null), new RuleElement.Terminal("if", null)))
            .kind());
  }

  /** A feature path reads a label too. */
  @Test
  void testUnboundPath() {
    final var linter = new GrammarLinter();
    final var bound = "start S; S --> N:n where equals(n.num, 'sg'); N{num: sg} --> 'dog';";

    assertTrue(linter.lint(parse(bound)).issues().isEmpty());
    assertTrue(linter.lint(parse(bound.replace("equals(n.", "equals(typo."))).hasErrors());
  }

  /** Alternatives share their constraints, so one that defines a label binds it for all. */
  @Test
  void testLabelOfOtherAlternative() {
    final var linter = new GrammarLinter();
    final var bound =
        "start S; S --> N:n 'q' | V:v 'q' where equals(n.num, 'sg') | equals(v.num, 'sg');"
            + " N{num: sg} --> 'a'; V{num: sg} --> 'b';";

    assertFalse(linter.lint(parse(bound)).hasErrors());
    assertTrue(linter.lint(parse(bound.replace("equals(v.", "equals(typo."))).hasErrors());
    final var separate =
        "start S; S --> N:n 'q'; S --> N 'r' where equals(n.num, 'sg'); N --> 'a';";
    assertTrue(linter.lint(parse(separate)).hasErrors());
  }

  /** The cost idiom is reported in any top-level conjunct, not only when it stands alone. */
  @Test
  void testCostIdiomInConjunction() {
    final var issues =
        issues(
            new GrammarLinter(),
            "start S; S --> N:n where not_empty(n), bogus(n):2; N --> 'dog';",
            "Soft group that never holds");

    assertEquals(1, issues.size());
  }

  private static Grammar parse(final String source) {
    return UnificationGrammarParserFactory.unvalidated(source).orElseThrow();
  }

  /** Rules built separately are checked separately, whatever objects they share. */
  @Test
  void testSharedConstraint() {
    final var labelled = parse("start S; S --> 'a':w 'b' where not_empty(w);").rules().get("S");
    final var plain = parse("start S; S --> 'a' 'b';").rules().get("S").getFirst();
    final var constraints = labelled.getFirst().constraints();
    final var grammar =
        Grammar.builder()
            .start("S")
            .add(new GrammarRule("S", labelled.getFirst().rhs(), constraints))
            .add(new GrammarRule("S", plain.rhs(), constraints))
            .build();

    final var unbound =
        new GrammarLinter()
            .lint(grammar).issues().stream()
                .filter(issue -> issue.title().equals("Unbound label in constraint"))
                .toList();
    assertEquals(1, unbound.size());
  }
}
