package com.libdbm.ugf.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.libdbm.ugf.Result;
import com.libdbm.ugf.constraints.Expression;
import com.libdbm.ugf.constraints.Predicates;
import com.libdbm.ugf.features.Binding;
import com.libdbm.ugf.features.Bindings;
import com.libdbm.ugf.features.FeaturePath;
import com.libdbm.ugf.features.StringConstant;
import com.libdbm.ugf.features.Structure;
import com.libdbm.ugf.features.Unifier;
import com.libdbm.ugf.features.Value;
import com.libdbm.ugf.features.Variable;
import com.libdbm.ugf.grammar.Grammar;
import com.libdbm.ugf.grammar.GrammarRule;
import com.libdbm.ugf.grammar.RuleElement;
import com.libdbm.ugf.grammar.loader.UnificationGrammarParserFactory;
import com.libdbm.ugf.lexer.Edge;
import com.libdbm.ugf.lexer.Graph;
import com.libdbm.ugf.lexer.Node;
import com.libdbm.ugf.lexer.TokenSource;
import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** Work and stack depth stay bounded as input grows (S-T2). */
class BoundTests {

  private static final int STACK = 512 * 1024;
  private static final Duration LIMIT = Duration.ofSeconds(20);

  private static final String COMMENTS =
      "start S; skip C; S --> W+; W --> [a-z]+; C --> '#' [a-z]*:t '\\n' where not_empty(t);";
  private static final String TRAILING =
      "start S; skip C; S --> W+; W --> [a-z]+; C --> '#' [a-z]* '\\n' where at_end();";

  private static Parser parser(final String source, final Limits limits) {
    final var grammar = UnificationGrammarParserFactory.parse(source).orElseThrow();
    final var options = new Options(limits, ParseObserver.NOOP, false);
    return ParserFactory.create(grammar, Predicates.standard(), options).orElseThrow();
  }

  /** Runs {@code task} on a thread with a small stack and returns its result. */
  private static <T> T small(final Supplier<T> task) {
    final var result = new AtomicReference<T>();
    final var failure = new AtomicReference<Throwable>();
    final var thread = new Thread(null, () -> result.set(task.get()), "small", STACK);
    thread.setDaemon(true);
    thread.setUncaughtExceptionHandler((source, thrown) -> failure.set(thrown));
    thread.start();
    try {
      thread.join(LIMIT.toMillis());
    } catch (final InterruptedException exception) {
      throw new IllegalStateException(exception);
    }
    assertNull(failure.get());
    assertTrue(!thread.isAlive(), "the task did not finish within " + LIMIT);
    return result.get();
  }

  private static long states(final String source, final String input) {
    final var result = parser(source, Limits.NONE).parse(input);
    assertEquals(Outcome.ACCEPTED, result.outcome());
    return result.statistics().states();
  }

  @Test
  void testConstrainedSkip() {
    final var parser = parser(COMMENTS, Limits.NONE);

    final var result = small(() -> parser.parse("a " + "#x\n".repeat(10_000) + "b"));

    assertEquals(Outcome.ACCEPTED, result.outcome());
  }

  @Test
  void testPositionalSkip() {
    final var parser = parser(TRAILING, Limits.NONE);
    final var comments = "#x\n".repeat(10_000);

    assertEquals(Outcome.ACCEPTED, small(() -> parser.parse("a " + comments)).outcome());
    assertEquals(Outcome.REJECTED, small(() -> parser.parse("a " + comments + "b")).outcome());
  }

  /** A single skip can be long, so the deadline is checked inside it. */
  @Test
  void testSkipDeadline() {
    final var parser = parser(TRAILING, Limits.NONE.deadline(Duration.ofMillis(1)));

    final var result = small(() -> parser.parse("a " + "#x\n".repeat(300_000)));

    assertEquals(Outcome.LIMIT, result.outcome());
  }

  @Test
  void testSkipInterrupt() {
    final var parser = parser(COMMENTS, Limits.NONE);

    final var result =
        small(
            () -> {
              Thread.currentThread().interrupt();
              return parser.parse("a " + "#x\n".repeat(100) + "b");
            });

    assertEquals(Outcome.CANCELLED, result.outcome());
  }

  /** Each token doubles the paths into the features, but not the features themselves. */
  @Test
  void testSharedFeatures() {
    for (final var leaf : List.of("e", "$Y")) {
      final var parser =
          parser(
              "start S; S{t: {l: $X, r: $X}} --> 'a' S{t: $X}; S{t: " + leaf + "} --> 'b';",
              Limits.NONE);

      final var result =
          assertTimeoutPreemptively(LIMIT, () -> parser.parse("a ".repeat(200) + "b"));

      assertEquals(Outcome.ACCEPTED, result.outcome());
    }
  }

  private static ParseTree chain(final int depth) {
    var tree = (ParseTree) new ParseTree.Leaf("x", 0, 1);
    for (var i = 0; i < depth; i++) {
      tree = new ParseTree.Node("N", null, List.of(tree), Structure.EMPTY, 0, 1);
    }
    return tree;
  }

  /** Indentation makes the display quadratic, so it uses a shallower tree than the text. */
  @Test
  void testDeepTree() {
    assertEquals("x", small(chain(20_000)::text));
    assertTrue(small(chain(5_000)::display).endsWith("'x' [0,1]\n"));
  }

  /** P1: a repetition of n elements takes O(n) states. */
  @Test
  void testRepetitionStates() {
    final var source = "start D; D --> S+; S --> N V; N --> 'dog'; V --> 'runs';";

    final var small = states(source, "dog runs ".repeat(100));
    final var large = states(source, "dog runs ".repeat(400));

    assertTrue(large < 5 * small, small + " states grew to " + large);
  }

  /** P2: cheap derivations are processed first, so expensive ones seldom propagate. */
  @Test
  void testWeightedStates() {
    final var source = new StringBuilder("start S; S --> C0+; ");
    for (var i = 0; i < 12; i++) {
      source.append("C").append(i).append(" --> T @").append(100 - 8 * i).append("; ");
      if (i < 11) {
        source.append("C").append(i).append(" --> C").append(i + 1).append("; ");
      }
    }
    source.append("T --> 'a' 'b';");

    final var result = parser(source.toString(), Limits.NONE).parse("a b ".repeat(20));

    assertEquals(20 * 12, result.penalty());
    assertTrue(result.statistics().states() < 20 * 60, "states: " + result.statistics().states());
  }

  /** A derivation can hold a part exponentially often; ambiguity checks visit it once. */
  @Test
  void testSharedDerivation() {
    final var source = new StringBuilder("start S0; ");
    for (var i = 0; i < 40; i++) {
      final var next = " S" + (i + 1);
      source.append("S").append(i).append(" -->").append(next).append(next).append("; ");
    }
    source.append("S40 --> A; A --> S40; A --> ;");
    final var grammar = UnificationGrammarParserFactory.parse(source.toString()).orElseThrow();

    for (final var diagnostics : List.of(false, true)) {
      final var options = new Options(Limits.NONE.tree(10), ParseObserver.NOOP, diagnostics);
      final var parser =
          ParserFactory.create(grammar, Predicates.standard(), options).orElseThrow();

      final var result = assertTimeoutPreemptively(LIMIT, () -> parser.parse(""));

      assertEquals(Outcome.LIMIT, result.outcome());
    }
  }

  /**
   * S-L6: alternatives of one span with different texts are kept apart where a constraint reads the
   * text, so a cheaper one does not hide one that the constraint accepts.
   */
  @Test
  void testAlternativeTexts() {
    final var grammar =
        UnificationGrammarParserFactory.parse(
                "start S; S --> X:x where equals(x, 'b'); X --> A; A --> B @1; A --> D; D --> F;"
                    + " B --> 'b'; F --> 'f';")
            .orElseThrow();
    final var cell =
        List.of(
            new Token("b", Structure.EMPTY, 0, 1, "B"), new Token("f", Structure.EMPTY, 0, 1, "F"));
    final var graph = TokenSource.alternatives(List.of(cell)).tokenize("").orElseThrow();

    final var result = ParserFactory.create(grammar).orElseThrow().parse(graph);

    assertEquals(Outcome.ACCEPTED, result.outcome());
    assertEquals(1, result.penalty());
  }

  private static Token token(final String text, final int start, final String category) {
    return new Token(text, Structure.EMPTY, start, start + 1, category);
  }

  /** A constraint can read the production's own text, so alternatives of it are kept apart too. */
  @Test
  void testProductionText() {
    final var parser =
        parser(
            "start S; S --> X where equals(S, 'b'); X --> A; X --> D @1; A --> F @1; D --> B;"
                + " B --> 'b'; F --> 'f';",
            Limits.NONE);
    final var first = token("f", 0, "F");
    final var second = token("b", 0, "B");

    for (final var cell : List.of(List.of(first, second), List.of(second, first))) {
      final var graph = TokenSource.alternatives(List.of(cell)).tokenize("").orElseThrow();

      assertEquals("b", parser.parse(graph).tree().text());
    }
  }

  /** A structure in which each of {@code depth} levels uses the one below twice. */
  private static Value shared(final int depth, final String leaf) {
    var value = (Value) new StringConstant(leaf);
    for (var level = 0; level < depth; level++) {
      value = Structure.EMPTY.with("l", value).with("r", value);
    }
    return value;
  }

  /** Structures that share parts merge in time bounded by their distinct parts. */
  @Test
  void testSharedMerge() {
    final var variable = new Variable("x");
    final var bound = Bindings.EMPTY.with("x", shared(60, "a"));

    assertTimeoutPreemptively(
        LIMIT,
        () -> {
          assertInstanceOf(
              Result.Success.class, Unifier.unify((Value) variable, shared(60, "a"), bound));
          assertInstanceOf(
              Result.Failure.class, Unifier.unify((Value) variable, shared(60, "b"), bound));
        });
  }

  /** The bytes allocated to parse {@code length} tokens before a token with two texts. */
  private static long allocated(final Parser parser, final int length) {
    final var cells = new ArrayList<List<Token>>();
    for (var index = 0; index < length; index++) {
      cells.add(List.of(token("a", index, "A")));
    }
    cells.add(List.of(token("y", length, "Z"), token("z", length, "Z")));
    final var graph = TokenSource.alternatives(cells).tokenize("").orElseThrow();
    final var bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    final var before = bean.getCurrentThreadAllocatedBytes();

    assertEquals(Outcome.ACCEPTED, parser.parse(graph).outcome());

    return bean.getCurrentThreadAllocatedBytes() - before;
  }

  /** The texts of all prefixes of a constituent share their parts. */
  @Test
  void testPrefixTexts() {
    final var parser =
        parser(
            "start S; S --> B:b where not_empty(b); B --> X Z; X --> X A | A; A --> 'a'; Z --> 'z';",
            Limits.NONE);
    allocated(parser, 100);

    final var small = allocated(parser, 8_000);
    final var large = allocated(parser, 16_000);

    assertTrue(large < small * 5 / 2, small + " bytes for half the tokens, then " + large);
  }

  /** Messages do not print structures that share parts in full (S-T2). */
  @Test
  void testSharedMessages() {
    final var cyclic =
        "start T; T --> S{t: $A, y: $A}; S{t: {l: $X, r: $X}, y: $Y} --> 'a' S{t: $X, y: $Y};"
            + " S{t: $Y, y: $Y} --> 'b' 'b';";
    final var deep = "start S; S{t: {l: $X, r: $X}} --> 'a' S{t: $X}; S{t: e} --> 'b' Z; Z --> ;";

    for (final var diagnostics : List.of(false, true)) {
      final var options = new Options(Limits.NONE, ParseObserver.NOOP, diagnostics);
      for (final var source : List.of(cyclic, deep)) {
        final var grammar = UnificationGrammarParserFactory.parse(source).orElseThrow();
        final var parser =
            ParserFactory.create(grammar, Predicates.standard(), options).orElseThrow();

        final var result =
            assertTimeoutPreemptively(LIMIT, () -> parser.parse("a ".repeat(60) + "b b"));

        assertEquals(Outcome.REJECTED, result.outcome());
      }
    }
  }

  /** Alternatives with a different start have a different text, though they join the same nodes. */
  @Test
  void testStaggeredStarts() {
    final var states = List.of("DEFAULT");
    final var from = new Node(0, 0, states);
    final var to = new Node(1, 2, states);
    final var whole = new Edge(0, from, to, 0, "ab", "F", Structure.EMPTY, 0);
    final var last = new Edge(1, from, to, 1, "b", "B", Structure.EMPTY, 0);

    for (final var text : List.of("b", "ab")) {
      for (final var cheap : List.of("F", "B")) {
        final var parser =
            parser(
                "start S; S --> X where equals(S, '%s'); X --> A; X --> D @1; A --> %s @1; D --> %s;"
                        .formatted(text, cheap, cheap.equals("F") ? "B" : "F")
                    + " B --> 'b'; F --> 'f';",
                Limits.NONE);
        for (final var edges : List.of(List.of(whole, last), List.of(last, whole))) {
          final var graph = new Graph(List.of(from, to), List.of(edges, List.of()), Set.of(1));

          assertEquals(text, parser.parse(graph, "ab").orElseThrow().tree().text());
        }
      }
    }
  }

  /** No name of a caller's feature affects how structures that are shared are told apart. */
  @Test
  void testFeatureNames() {
    final var parser =
        parser(
            "start S; S --> P{a: $A, b: $B} Q{a: $A} R{b: $B}; P --> 'p'; Q --> 'q'; R --> 'r';",
            Limits.NONE);
    final var variable = new Variable("v");
    final var first =
        new Token("p", Structure.EMPTY.with("a", variable).with("b", variable), 0, 1, "P");
    final var one = Structure.EMPTY.with("'shared", new StringConstant("1"));
    final var two = Structure.EMPTY.with("'shared", new StringConstant("2"));
    final var left = new Token("q", Structure.EMPTY.with("a", one), 1, 2, "Q");
    final var right = new Token("q", Structure.EMPTY.with("a", two), 1, 2, "Q");
    final var end = new Token("r", Structure.EMPTY.with("b", one), 2, 3, "R");

    for (final var cell : List.of(List.of(left, right), List.of(right, left))) {
      final var graph =
          TokenSource.alternatives(List.of(List.of(first), cell, List.of(end)))
              .tokenize("")
              .orElseThrow();

      assertEquals(Outcome.ACCEPTED, parser.parse(graph).outcome());
    }
  }

  /** A text too long for a string ends the parse with a reason (S-T2). */
  @Test
  void testLongText() {
    final var parser =
        parser("start S; S --> A+ Z where not_empty(S); A --> 'a'; Z --> 'z';", Limits.NONE);
    final var text = "x".repeat(1 << 20);
    final var cells = new ArrayList<List<Token>>();
    for (var index = 0; index < 1_100; index++) {
      cells.add(List.of(token(text, index, "A")));
    }
    cells.add(List.of(token("z", cells.size(), "Z")));

    final var result = parser.parse(TokenSource.alternatives(cells).tokenize("").orElseThrow());

    assertEquals(Outcome.LIMIT, result.outcome());
    assertEquals(Stop.TEXT, result.stop().resource());
  }

  /** Selecting a tree on a dense cycle takes bounded work and gives a whole tree (S-T2). */
  @Test
  void testDenseCycle() {
    final var count = 12;
    final var source = new StringBuilder("start S; S --> A0 A0; A0 --> 'x' T; T --> 'y';");
    for (var from = 0; from < count; from++) {
      for (var to = 0; to < count; to++) {
        if (from != to) {
          source.append(" A%d --> A%d;".formatted(from, to));
        }
      }
    }
    final var parser = parser(source.toString(), Limits.NONE);

    final var result = assertTimeoutPreemptively(LIMIT, () -> parser.parse("x y x y"));

    assertEquals(Outcome.ACCEPTED, result.outcome());
    assertTrue(result.ambiguous());
    assertEquals("xyxy", result.tree().text());
  }

  /** Equal structures from two derivations are compared once per distinct part (S-T2). */
  @Test
  void testEqualBranches() {
    final var parser =
        parser(
            """
            start S; S --> T{t: $X}; T{t: $X} --> P{t: $X} | Q{t: $X};
            P{t: {l: $X, r: $X}} --> 'a' P{t: $X}; P{t: q} --> 'a' Z;
            Q{t: {l: $X, r: $X}} --> 'a' Q{t: $X}; Q{t: q} --> 'a' Z; Z --> ;
            """,
            Limits.NONE);

    final var result =
        assertTimeoutPreemptively(LIMIT, () -> parser.parse("a ".repeat(60).strip()));

    assertEquals(Outcome.ACCEPTED, result.outcome());
    assertTrue(result.ambiguous());
  }

  /** Structures nested through constituent bindings compare and hash at any depth (S-T2). */
  @Test
  void testNestedBindings() {
    final Supplier<Structure> nested =
        () -> {
          var structure = Structure.builder().with("z", "q").build();
          for (var index = 0; index < 20_000; index++) {
            structure = Structure.builder().with("k", Binding.of("t", structure)).build();
          }
          return structure;
        };

    assertTrue(small(() -> nested.get().equals(nested.get())));
    assertTrue(small(() -> nested.get().hashCode() == nested.get().hashCode()));
  }

  /** A graph of {@code count} tokens in which each edge can also skip a node. */
  private static Graph wide(final int count) {
    final var nodes = new ArrayList<Node>();
    for (var index = 0; index <= count; index++) {
      nodes.add(new Node(index, index, List.of("DEFAULT")));
    }
    final var outgoing = new ArrayList<List<Edge>>();
    var id = 0;
    for (var from = 0; from <= count; from++) {
      final var edges = new ArrayList<Edge>();
      for (var to = from + 1; to <= Math.min(from + 2, count); to++) {
        edges.add(
            new Edge(id++, nodes.get(from), nodes.get(to), from, "a", "A", Structure.EMPTY, 0));
      }
      outgoing.add(edges);
    }
    return new Graph(nodes, outgoing, Set.of(count));
  }

  /** Counting the tokens before each node of a branching graph observes the deadline (S-T2). */
  @Test
  void testPositionDeadline() {
    final var parser =
        parser(
            "start S; S --> L; L --> L {TOKEN}; L --> {TOKEN} where at_start();",
            Limits.NONE.deadline(Duration.ofMillis(200)));
    final var graph = wide(30_000);

    final var result = assertTimeoutPreemptively(Duration.ofSeconds(3), () -> parser.parse(graph));

    assertEquals(Outcome.LIMIT, result.outcome());
    assertEquals(Stop.DEADLINE, result.stop().resource());
  }

  /** Building the tree of a long list takes linear time. */
  @Test
  void testLongList() {
    final var parser = parser("start S; S --> A+; A --> 'a';", Limits.NONE);

    final var result = assertTimeoutPreemptively(LIMIT, () -> parser.parse("a ".repeat(200_000)));

    final var root = assertInstanceOf(ParseTree.Node.class, result.tree());
    assertEquals(200_000, root.children().size());
  }

  /** Choosing among the derivations of a long ambiguous list takes linear time. */
  @Test
  void testAmbiguousList() {
    final var parser =
        parser("start S; S --> (A | B)+; A --> 'a' Z; B --> 'a' Z; Z --> ;", Limits.NONE);

    final var result =
        assertTimeoutPreemptively(LIMIT, () -> parser.parse("a ".repeat(40_000).strip()));

    assertEquals(Outcome.ACCEPTED, result.outcome());
    assertTrue(result.ambiguous());
  }

  /** A node that the enhancer adds past the end of the input is refused, not read (S-L6). */
  @Test
  void testEnhancedGraph() {
    final var options = new Options(Limits.NONE, ParseObserver.NOOP, false, graph -> wide(6));
    final var parser =
        ParserFactory.create(
                UnificationGrammarParserFactory.parse(
                        "start S; S --> {TOKEN}+ where equals(S, 'b');")
                    .orElseThrow(),
                Predicates.standard(),
                options)
            .orElseThrow();

    assertInstanceOf(Result.Failure.class, parser.parse(wide(2), "aa"));
  }

  /** A form feed can be written in a literal, as in a regex. */
  @Test
  void testFormFeed() {
    final var parser = parser("start S; whitespace none; S --> '\\f' Z; Z --> ;", Limits.NONE);

    assertEquals(Outcome.ACCEPTED, parser.parse("\f").outcome());
    assertEquals(Outcome.REJECTED, parser.parse("f").outcome());
  }

  /** Tokens that differ in text share states if a constraint reads only features (S-L6). */
  @Test
  void testFeatureConstraints() {
    final var cells = new ArrayList<List<Token>>();
    for (var index = 0; index < 14; index++) {
      cells.add(List.of(token("a", index, "A"), token("b", index, "A")));
    }
    final var graph = TokenSource.alternatives(cells).tokenize("").orElseThrow();
    for (final var constraint :
        List.of(
            "has_feature(l, 'f')", "agree(l, l)", "is_bound(l)", "feature_eq(l, 'f', l, 'f')")) {
      final var parser =
          parser(
              "start S; S --> L:l where " + constraint + "; L{f: x} --> L {TOKEN} | {TOKEN};",
              Limits.NONE);

      final var result = parser.parse(graph);

      assertEquals(Outcome.ACCEPTED, result.outcome(), constraint);
      assertTrue(result.statistics().states() < 100, constraint);
    }
  }

  /** The positions of a node are built once, however many constituents start there. */
  @Test
  void testDensePositions() {
    final var count = 200;
    final var nodes = new ArrayList<Node>();
    for (var index = 0; index <= count; index++) {
      nodes.add(new Node(index, index, List.of("DEFAULT")));
    }
    final var outgoing = new ArrayList<List<Edge>>();
    var id = 0;
    for (var from = 0; from <= count; from++) {
      final var edges = new ArrayList<Edge>();
      for (var to = from + 1; to <= count; to++) {
        edges.add(
            new Edge(id++, nodes.get(from), nodes.get(to), from, "k", "K", Structure.EMPTY, 0));
      }
      outgoing.add(edges);
    }
    final var graph = new Graph(nodes, outgoing, Set.of(count));
    final var bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    final var thread = Thread.currentThread().threadId();
    final var plain = parser("start S; S --> W W; W --> {TOKEN};", Limits.NONE);
    final var constrained =
        parser("start S; S --> W W; W --> {TOKEN} where !at_position('9999');", Limits.NONE);
    plain.parse(graph);
    constrained.parse(graph);

    final var before = bean.getThreadAllocatedBytes(thread);
    plain.parse(graph);
    final var between = bean.getThreadAllocatedBytes(thread);
    constrained.parse(graph);
    final var after = bean.getThreadAllocatedBytes(thread);

    final var extra = (after - between) - (between - before);
    assertTrue(extra < 120_000_000, "allocated " + extra);
  }

  /** Positions on a plain list take memory linear in its length (S-T2). */
  @Test
  void testListPositions() {
    final var tokens = new ArrayList<Token>();
    for (var index = 0; index < 48_000; index++) {
      tokens.add(token("a", index, "A"));
    }
    final var graph = TokenSource.of(tokens).tokenize("").orElseThrow();
    final var parser = parser("start S; S --> {TOKEN} where at_start();", Limits.NONE);
    final var bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    final var thread = Thread.currentThread().threadId();
    parser.parse(graph);

    final var before = bean.getThreadAllocatedBytes(thread);
    final var result = parser.parse(graph);
    final var allocated = bean.getThreadAllocatedBytes(thread) - before;

    assertEquals(Outcome.REJECTED, result.outcome());
    assertTrue(allocated < 80_000_000, "allocated " + allocated);
  }

  /** A position counts the tokens on any path, also where their numbers differ (S-C7). */
  @Test
  void testBranchPositions() {
    final var graph = wide(10);
    for (var count = 1; count <= 12; count++) {
      final var parser =
          parser(
              "start S; S --> L T; L --> L {TOKEN} | {TOKEN}; T --> {TOKEN} where at_position('"
                  + (count - 1)
                  + "');",
              Limits.NONE);

      // Ten offsets in tokens of length one or two take five to ten tokens.
      final var expected = count >= 5 && count <= 10 ? Outcome.ACCEPTED : Outcome.REJECTED;
      assertEquals(expected, parser.parse(graph).outcome(), "tokens " + count);
    }
  }

  /** Labels can be named freely through the API: a constraint reads each by its own name. */
  @Test
  void testLabelNames() {
    for (final var names :
        List.of(List.of("x", "x'"), List.of("x'", "x"), List.of("x", "y"), List.of("x''", "x'"))) {
      for (final var read : names) {
        final var rule =
            new GrammarRule(
                new GrammarRule.LHS("S", Structure.EMPTY),
                List.of(
                    new RuleElement.Nonterminal(
                        "X", names.getFirst(), Structure.EMPTY.with("f", new Variable("F"))),
                    new RuleElement.Nonterminal("X", names.getLast(), Structure.EMPTY)),
                List.of(
                    new Expression.Call("not_empty", List.of(new FeaturePath(List.of(read)))),
                    new Expression.Not(
                        new Expression.Call(
                            "has_feature",
                            List.of(
                                new FeaturePath(List.of(names.getFirst())),
                                StringConstant.of("f"))))));
        final var word =
            new GrammarRule(
                new GrammarRule.LHS("X", Structure.EMPTY),
                List.of(new RuleElement.Terminal("a", null)),
                List.of());
        final var grammar = Grammar.builder().start("S").add(rule).add(word).build();
        final var parser = ParserFactory.create(grammar).orElseThrow();

        assertEquals(Outcome.ACCEPTED, parser.parse("a a").outcome(), names + " " + read);
      }
    }
  }

  /** The caller's own graph is checked too, whatever the enhancer makes of it (S-L6). */
  @Test
  void testGivenGraph() {
    final var options = new Options(Limits.NONE, ParseObserver.NOOP, false, graph -> wide(1));
    final var grammar =
        UnificationGrammarParserFactory.parse("start S; S --> {TOKEN};").orElseThrow();
    final var parser = ParserFactory.create(grammar, Predicates.standard(), options).orElseThrow();

    assertInstanceOf(Result.Failure.class, parser.parse(wide(2), "a"));
    assertInstanceOf(Result.Success.class, parser.parse(wide(1), "a"));
  }
}
