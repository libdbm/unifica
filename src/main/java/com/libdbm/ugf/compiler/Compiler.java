package com.libdbm.ugf.compiler;

import com.libdbm.ugf.ErrorDetails;
import com.libdbm.ugf.Patterns;
import com.libdbm.ugf.Result;
import com.libdbm.ugf.constraints.Expression;
import com.libdbm.ugf.constraints.Plan;
import com.libdbm.ugf.constraints.Predicates;
import com.libdbm.ugf.features.StringConstant;
import com.libdbm.ugf.features.Structure;
import com.libdbm.ugf.features.Value;
import com.libdbm.ugf.features.Variable;
import com.libdbm.ugf.grammar.Grammar;
import com.libdbm.ugf.grammar.GrammarRule;
import com.libdbm.ugf.grammar.RuleElement;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Compiles a source {@link Grammar} against a {@link Predicates} registry into an immutable {@link
 * Compiled} grammar (CMP-1). Every consumer (lexer, parser, generator) starts from the result, so
 * preparation happens once and the same way everywhere.
 *
 * <ol>
 *   <li>Each lexical production becomes one atomic {@link Lexeme} (S-G2).
 *   <li>Each syntactic production becomes a {@link Production}; inline literals and regexes become
 *       shared anonymous lexemes (S-G3), and repetition and alternation are lowered into auxiliary
 *       productions (S-G4).
 *   <li>Constraints become {@link Plan}s, and the whole grammar is validated: undefined symbols,
 *       unknown predicates and arity (S-C8), weight placement (S-C6), and invalid constant regexes.
 *       Every error is reported.
 *   <li>Every {@code skip} declaration must name a lexical production.
 *   <li>Ids are assigned in compilation order; nullable symbols and the production index are
 *       computed.
 * </ol>
 */
public final class Compiler {

  /** The grammar failed validation; {@link ErrorDetails#issues()} lists every problem. */
  public static final String INVALID = "grammar.invalid";

  private static final Pattern WHITESPACE = Pattern.compile("\\s+");

  private final Grammar grammar;
  private final Predicates predicates;
  private final List<String> errors = new ArrayList<>();
  private final List<Lexeme> lexemes = new ArrayList<>();
  private final Map<String, Lexeme> anonymous = new HashMap<>();
  private final List<Production> productions = new ArrayList<>();
  private int counter;

  /** The position of the next element of the production being lowered (S-P3). */
  private int position;

  private Compiler(final Grammar grammar, final Predicates predicates) {
    this.grammar = grammar;
    this.predicates = predicates;
  }

  /** Compiles {@code grammar}; a failure lists every validation error. */
  public static Result<Compiled, ErrorDetails> compile(
      final Grammar grammar, final Predicates predicates) {
    return new Compiler(grammar, predicates).run();
  }

  /** Appends {@code regex}, inside a named group when it is labelled. */
  private static void group(
      final String label,
      final String regex,
      final StringBuilder pattern,
      final List<String> labels) {
    if (label == null) {
      pattern.append(regex);
      return;
    }
    pattern.append("(?<").append(Lexeme.group(labels.size())).append('>').append(regex).append(')');
    labels.add(label);
  }

  /**
   * The features that link an auxiliary production to the production it was lowered from: one
   * feature per variable the lowered elements use, holding that variable. Written both on the
   * auxiliary's left-hand side and on its reference, it makes bindings flow in and out exactly as
   * in the expansion (S-G4, S-F5).
   */
  private static Structure link(final RuleElement element) {
    final var names = new TreeSet<String>();
    variables(element, names);
    final var builder = Structure.builder();
    for (final var name : names) {
      builder.with("$" + name, new Variable(name));
    }
    return builder.build();
  }

  private static void variables(final RuleElement element, final Set<String> names) {
    switch (element) {
      case RuleElement.Nonterminal nonterminal -> variables(nonterminal.features(), names);
      case RuleElement.TokenMatch match -> variables(match.features(), names);
      case RuleElement.Repetition repetition -> variables(repetition.element(), names);
      case RuleElement.Alternation alternation ->
          alternation.options().forEach(option -> variables(option, names));
      case RuleElement.Sequence sequence ->
          sequence.elements().forEach(inner -> variables(inner, names));
      default -> {}
    }
  }

  // ---------------------------------------------------------------- lexemes

  private static void variables(final Value value, final Set<String> names) {
    switch (value) {
      case Variable variable -> names.add(variable.name());
      case Structure structure ->
          structure.keys().forEach(key -> variables(structure.get(key), names));
      default -> {}
    }
  }

  private static String base(final RuleElement element) {
    return switch (element) {
      case RuleElement.Nonterminal nonterminal -> nonterminal.name();
      case RuleElement.Terminal terminal -> "term";
      case RuleElement.Regex regex -> "regex";
      case RuleElement.Sequence sequence -> "seq";
      case RuleElement.Alternation alternation -> "alt";
      default -> "elem";
    };
  }

  private static void collect(final Expression expression, final List<Expression.Call> calls) {
    switch (expression) {
      case Expression.And and -> and.terms().forEach(term -> collect(term, calls));
      case Expression.Or or -> or.terms().forEach(term -> collect(term, calls));
      case Expression.Not not -> collect(not.term(), calls);
      case Expression.Call call -> calls.add(call);
      case Expression.Literal literal -> {}
      case Expression.Weighted weighted -> collect(weighted.term(), calls);
    }
  }

  private Result<Compiled, ErrorDetails> run() {
    for (final var rule : grammar.declarations()) {
      final var plan = plan(rule);
      if (rule.kind() == GrammarRule.Kind.LEXICAL) {
        lexeme(rule, plan);
      } else {
        production(rule, plan);
      }
    }
    final var nullable = nullable();
    associate(nullable);
    final var index = new LinkedHashMap<String, List<Production>>();
    for (final var production : productions) {
      index.computeIfAbsent(production.symbol(), symbol -> new ArrayList<>()).add(production);
    }
    final var categories = new HashSet<String>();
    for (final var lexeme : lexemes) {
      if (!lexeme.anonymous()) {
        categories.add(lexeme.category());
      }
    }
    validate(index, categories);
    if (!errors.isEmpty()) {
      return Result.failure(ErrorDetails.of(INVALID, errors));
    }
    final var whitespace = whitespace();
    if (!errors.isEmpty()) {
      return Result.failure(ErrorDetails.of(INVALID, errors));
    }
    return Result.success(
        new Compiled(
            grammar.start(),
            lexemes,
            productions,
            predicates,
            whitespace,
            nullable,
            index,
            categories,
            grammar.skips()));
  }

  /** The whitespace pattern: the default {@code \\s+}, none, or the grammar's own (S-L4). */
  private Pattern whitespace() {
    if (grammar.whitespace() == null) {
      return WHITESPACE;
    }
    if (grammar.whitespace().isEmpty()) {
      return null;
    }
    return switch (Patterns.compile(grammar.whitespace())) {
      case Result.Success<Pattern, ErrorDetails>(var pattern) -> pattern;
      case Result.Failure<Pattern, ErrorDetails>(var error) -> {
        errors.add("whitespace: " + error.message());
        yield null;
      }
    };
  }

  /**
   * The Java form of a grammar regex, or {@code null} after reporting it is not portable (S-L7).
   */
  private String portable(final String owner, final String regex) {
    return switch (Patterns.fragment(regex)) {
      case Result.Success<String, ErrorDetails>(var java) -> java;
      case Result.Failure<String, ErrorDetails>(var error) -> {
        errors.add(owner + ": " + error.message());
        yield null;
      }
    };
  }

  private Plan plan(final GrammarRule rule) {
    return switch (Plan.of(rule.constraints())) {
      case Result.Success<Plan, ErrorDetails>(var plan) -> plan;
      case Result.Failure<Plan, ErrorDetails>(var error) -> {
        error.issues().forEach(issue -> errors.add(rule.lhs().symbol() + ": " + issue));
        yield Plan.EMPTY;
      }
    };
  }

  /** Compiles a lexical production into one atomic lexeme (CMP-2). */
  private void lexeme(final GrammarRule rule, final Plan plan) {
    final var symbol = rule.lhs().symbol();
    final var pattern = new StringBuilder();
    final var states = new ArrayList<String>();
    final var labels = new ArrayList<String>();
    final var reported = errors.size();
    for (final var element : rule.rhs()) {
      append(symbol, element, pattern, states, labels);
    }
    if (errors.size() > reported) {
      return;
    }
    if (pattern.isEmpty()) {
      errors.add(symbol + ": lexical production matches no characters");
      return;
    }
    try {
      lexemes.add(
          new Lexeme(
              lexemes.size(),
              symbol,
              Pattern.compile(pattern.toString()),
              rule.lhs().features(),
              states,
              rule.transition(),
              plan,
              rule.cost(),
              labels,
              false));
    } catch (final PatternSyntaxException exception) {
      errors.add(symbol + ": invalid pattern: " + exception.getDescription());
    }
  }

  private void append(
      final String symbol,
      final RuleElement element,
      final StringBuilder pattern,
      final List<String> states,
      final List<String> labels) {
    switch (element) {
      case RuleElement.Terminal terminal ->
          group(terminal.label(), Pattern.quote(terminal.text()), pattern, labels);
      case RuleElement.Regex regex -> {
        final var java = portable(symbol, regex.pattern());
        if (java != null) {
          group(regex.label(), "(?:" + java + ")", pattern, labels);
        }
      }
      case RuleElement.StateAnnotation annotation -> states.add(annotation.state());
      case RuleElement.Alternation alternation -> {
        pattern.append("(?:");
        for (var i = 0; i < alternation.options().size(); i++) {
          if (i > 0) {
            pattern.append('|');
          }
          append(symbol, alternation.options().get(i), pattern, states, labels);
        }
        pattern.append(')');
      }
      case RuleElement.Repetition repetition -> {
        pattern.append("(?:");
        append(symbol, repetition.element(), pattern, states, labels);
        pattern
            .append(')')
            .append(
                switch (repetition.quantifier()) {
                  case ONE_OR_MORE -> '+';
                  case ZERO_OR_MORE -> '*';
                  case OPTIONAL -> '?';
                });
      }
      case RuleElement.Sequence sequence -> {
        for (final var inner : sequence.elements()) {
          append(symbol, inner, pattern, states, labels);
        }
      }
      case RuleElement.TokenMatch match ->
          errors.add(symbol + ": a lexical production cannot contain {TOKEN}");
      case RuleElement.Nonterminal nonterminal ->
          errors.add(
              symbol + ": a lexical production cannot contain the symbol " + nonterminal.name());
    }
  }

  /**
   * The shared anonymous lexeme for an inline literal or regex (CMP-3); none if {@code regex} is
   * {@code null} because it was not portable.
   */
  private String anonymous(final String category, final String regex) {
    if (regex != null && !anonymous.containsKey(category)) {
      try {
        final var lexeme =
            new Lexeme(
                lexemes.size(),
                category,
                Pattern.compile(regex),
                Structure.EMPTY,
                List.of(),
                null,
                Plan.EMPTY,
                0,
                List.of(),
                true);
        lexemes.add(lexeme);
        anonymous.put(category, lexeme);
      } catch (final PatternSyntaxException exception) {
        errors.add(category + ": invalid pattern: " + exception.getDescription());
      }
    }
    return category;
  }

  private void production(final GrammarRule rule, final Plan plan) {
    position = 0;
    final var rhs = parts(rule.lhs().symbol(), rule.rhs());
    add(rule.lhs().symbol(), rule.lhs().features(), rhs, plan, rule.cost(), false);
  }

  private void add(
      final String symbol,
      final Structure features,
      final List<Part> rhs,
      final Plan plan,
      final long cost,
      final boolean auxiliary) {
    productions.add(
        new Production(
            productions.size(),
            symbol,
            features,
            rhs.stream().map(Part::element).toList(),
            rhs.stream().map(Part::position).toList(),
            plan,
            cost,
            auxiliary));
  }

  /** Lowers elements in written order, giving each its position. */
  private List<Part> parts(final String symbol, final List<RuleElement> elements) {
    final var parts = new ArrayList<Part>();
    for (final var element : elements) {
      parts.add(part(symbol, element));
    }
    return parts;
  }

  private Part part(final String symbol, final RuleElement element) {
    final var start = position;
    final var lowered = element(symbol, element);
    if (!(element instanceof RuleElement.Repetition
        || element instanceof RuleElement.Alternation
        || element instanceof RuleElement.Sequence)) {
      position++;
    }
    return new Part(lowered, start);
  }

  /**
   * A new auxiliary symbol, whose productions {@code lower} adds. Equal groups never share one: a
   * constituent of one group inside an equal group would look like a cycle (S-P9).
   */
  private String auxiliary(final String prefix, final Consumer<String> lower) {
    final var name = fresh(prefix);
    lower.accept(name);
    return name;
  }

  private Element element(final String symbol, final RuleElement element) {
    return switch (element) {
      case RuleElement.Nonterminal nonterminal ->
          new Element.Symbol(nonterminal.name(), nonterminal.label(), nonterminal.features());
      case RuleElement.Terminal terminal ->
          new Element.Terminal(
              anonymous("'" + terminal.text() + "'", Pattern.quote(terminal.text())),
              terminal.label());
      case RuleElement.Regex regex ->
          new Element.Terminal(
              anonymous(regex.pattern(), portable(symbol, regex.pattern())), regex.label());
      case RuleElement.TokenMatch match -> new Element.Token(match.label(), match.features());
      case RuleElement.Repetition repetition ->
          new Element.Symbol(repeat(symbol, repetition), null, link(repetition));
      case RuleElement.Alternation alternation ->
          new Element.Symbol(choose(symbol, alternation), null, link(alternation));
      case RuleElement.Sequence sequence ->
          new Element.Symbol(group(symbol, sequence), null, link(sequence));
      case RuleElement.StateAnnotation annotation -> {
        errors.add(symbol + ": a state annotation is only allowed in a lexical production");
        yield new Element.Token(null, Structure.EMPTY);
      }
    };
  }

  /** The next auxiliary symbol name with {@code prefix} that no grammar rule uses (S-G5). */
  private String fresh(final String prefix) {
    var name = prefix + counter++;
    while (grammar.rules().containsKey(name)) {
      name = prefix + counter++;
    }
    return name;
  }

  /** Lowers a repetition into an auxiliary symbol (CMP-5). */
  private String repeat(final String symbol, final RuleElement.Repetition repetition) {
    final var suffix =
        switch (repetition.quantifier()) {
          case ONE_OR_MORE -> "_plus";
          case ZERO_OR_MORE -> "_star";
          case OPTIONAL -> "_opt";
        };
    return auxiliary(
        base(repetition.element()) + suffix + "_", name -> repeat(symbol, repetition, name));
  }

  private void repeat(
      final String symbol, final RuleElement.Repetition repetition, final String name) {
    final var link = link(repetition);
    final var inner = part(symbol, repetition.element());
    final var self = new Part(new Element.Symbol(name, null, link), inner.position());
    switch (repetition.quantifier()) {
      case ONE_OR_MORE -> {
        add(name, link, List.of(inner, self), Plan.EMPTY, 0, true);
        add(name, link, List.of(inner), Plan.EMPTY, 0, true);
      }
      case ZERO_OR_MORE -> {
        add(name, link, List.of(inner, self), Plan.EMPTY, 0, true);
        add(name, link, List.of(), Plan.EMPTY, 0, true);
      }
      case OPTIONAL -> {
        add(name, link, List.of(inner), Plan.EMPTY, 0, true);
        add(name, link, List.of(), Plan.EMPTY, 0, true);
      }
    }
  }

  /** Lowers an alternation into an auxiliary symbol with one production per option. */
  private String choose(final String symbol, final RuleElement.Alternation alternation) {
    return auxiliary(
        "alt_",
        name -> {
          for (final var option : alternation.options()) {
            final var elements =
                option instanceof RuleElement.Sequence sequence
                    ? sequence.elements()
                    : List.of(option);
            add(name, link(alternation), parts(symbol, elements), Plan.EMPTY, 0, true);
          }
        });
  }

  /** Lowers a parenthesised sequence into an auxiliary symbol with one production (S-G4). */
  private String group(final String symbol, final RuleElement.Sequence sequence) {
    return auxiliary(
        "seq_",
        name -> add(name, link(sequence), parts(symbol, sequence.elements()), Plan.EMPTY, 0, true));
  }

  private void validate(final Map<String, List<Production>> index, final Set<String> categories) {
    for (final var skip : grammar.skips()) {
      if (!categories.contains(skip)) {
        errors.add("skip " + skip + " does not name a lexical production");
      }
    }
    if (!grammar.rules().isEmpty()
        && !index.containsKey(grammar.start())
        && !categories.contains(grammar.start())) {
      errors.add("start symbol " + grammar.start() + " is not defined");
    }
    for (final var production : productions) {
      for (final var element : production.rhs()) {
        if (element instanceof Element.Symbol symbol
            && !index.containsKey(symbol.name())
            && !categories.contains(symbol.name())) {
          errors.add(production.symbol() + ": undefined symbol " + symbol.name());
        }
      }
      check(production.symbol(), production.plan());
    }
    for (final var lexeme : lexemes) {
      check(lexeme.category(), lexeme.plan());
    }
  }

  /** Checks every call in a plan against the registry (S-C8). */
  private void check(final String symbol, final Plan plan) {
    final var calls = new ArrayList<Expression.Call>();
    plan.required().forEach(expression -> collect(expression, calls));
    plan.soft().forEach(group -> collect(group.expression(), calls));
    for (final var call : calls) {
      final var entry = predicates.entry(call.name());
      if (entry == null) {
        errors.add(symbol + ": unknown predicate " + call.name());
      } else if (!entry.accepts(call.args().size())) {
        errors.add(
            symbol
                + ": predicate "
                + call.name()
                + " expects "
                + entry.minimum()
                + (entry.maximum() == entry.minimum()
                    ? ""
                    : ".." + (entry.maximum() == Integer.MAX_VALUE ? "n" : entry.maximum()))
                + " arguments, got "
                + call.args().size());
      } else if (call.name().equals("matches")
          && call.args().get(1) instanceof StringConstant(String regex)) {
        if (Patterns.compile(regex) instanceof Result.Failure<Pattern, ErrorDetails>(var error)) {
          errors.add(symbol + ": invalid regex in matches: " + error.message());
        }
      }
    }
  }

  /**
   * Makes each repetition {@code name --> X name} left-recursive, {@code name --> name X}, so that
   * a list of n elements takes O(n) states instead of O(n^2). The children come out in the same
   * order (S-P8). Three kinds of repetition keep their form. When {@code X} can be empty the two
   * forms select different trees among ambiguous ones (S-P3). When {@code X} can derive {@code
   * name} alone, a prefix of the list would be a constituent of its own first element, a cycle that
   * loses derivations (S-P9). When {@code X} shares variables, the forms can accept different
   * inputs: a completed constituent's features hold copies of the structures bound to its variables
   * (S-F5), so which elements still share a part depends on the nesting.
   */
  private void associate(final Set<String> nullable) {
    // The repetition can derive X alone, so X can derive the repetition alone if one cycle has
    // both.
    final var cycles = cycles(nullable);
    for (var index = 0; index < productions.size(); index++) {
      final var production = productions.get(index);
      final var rhs = production.rhs();
      if (production.auxiliary()
          && production.features().isEmpty()
          && rhs.size() == 2
          && rhs.getLast() instanceof Element.Symbol self
          && self.name().equals(production.symbol())
          && !(rhs.getFirst() instanceof Element.Symbol element
              && (nullable.contains(element.name())
                  || cycles.get(production.symbol()).equals(cycles.get(element.name()))))) {
        productions.set(
            index,
            new Production(
                production.id(),
                production.symbol(),
                production.features(),
                List.of(self, rhs.getFirst()),
                production.positions().reversed(),
                production.plan(),
                production.cost(),
                true));
      }
    }
  }

  /**
   * A number for each symbol, equal for two symbols if each can derive the other with nothing
   * beside it. Takes time linear in the grammar, and does not recurse.
   */
  private Map<String, Integer> cycles(final Set<String> nullable) {
    final var targets = new LinkedHashMap<String, List<String>>();
    final var sources = new HashMap<String, List<String>>();
    for (final var production : productions) {
      final var symbol = production.symbol();
      final var units = units(production.rhs(), nullable);
      targets.computeIfAbsent(symbol, ignored -> new ArrayList<>()).addAll(units);
      units.forEach(
          unit -> sources.computeIfAbsent(unit, ignored -> new ArrayList<>()).add(symbol));
    }
    // Kosaraju's algorithm: symbols in the order they are finished, then backwards from the last.
    final var finished = new ArrayDeque<String>();
    final var reached = new HashSet<String>();
    final var path = new ArrayDeque<Step>();
    for (final var symbol : targets.keySet()) {
      if (reached.add(symbol)) {
        path.push(new Step(symbol, targets.get(symbol).iterator()));
      }
      while (!path.isEmpty()) {
        final var step = path.peek();
        if (!step.rest().hasNext()) {
          finished.push(path.pop().symbol());
          continue;
        }
        final var next = step.rest().next();
        if (reached.add(next)) {
          path.push(new Step(next, targets.getOrDefault(next, List.of()).iterator()));
        }
      }
    }
    final var cycles = new HashMap<String, Integer>();
    for (final var symbol : finished) {
      final var pending = new ArrayDeque<>(List.of(symbol));
      final var number = cycles.size();
      while (!pending.isEmpty()) {
        final var member = pending.pop();
        if (cycles.putIfAbsent(member, number) == null) {
          pending.addAll(sources.getOrDefault(member, List.of()));
        }
      }
    }
    return cycles;
  }

  /** A symbol on the path of the search in {@link #cycles}, and what it has yet to visit. */
  private record Step(String symbol, Iterator<String> rest) {}

  /** The symbols in {@code rhs} that can stand alone, because every other element can be empty. */
  private static List<String> units(final List<Element> rhs, final Set<String> nullable) {
    final var solid =
        rhs.stream()
            .filter(
                element ->
                    !(element instanceof Element.Symbol symbol && nullable.contains(symbol.name())))
            .toList();
    return (solid.isEmpty() ? rhs : solid.size() == 1 ? solid : List.<Element>of())
        .stream()
            .filter(Element.Symbol.class::isInstance)
            .map(element -> ((Element.Symbol) element).name())
            .toList();
  }

  /** Symbols that derive the empty string, by fixed point (CMP-7). */
  private Set<String> nullable() {
    final var nullable = new HashSet<String>();
    var changed = true;
    while (changed) {
      changed = false;
      for (final var production : productions) {
        if (!nullable.contains(production.symbol())
            && production.rhs().stream()
                .allMatch(
                    element ->
                        element instanceof Element.Symbol symbol
                            && nullable.contains(symbol.name()))) {
          nullable.add(production.symbol());
          changed = true;
        }
      }
    }
    return nullable;
  }

  /** A lowered element and its position. */
  private record Part(Element element, int position) {}
}
