package com.libdbm.ugf.parser;

import com.libdbm.ugf.compiler.Element;
import com.libdbm.ugf.compiler.Production;
import com.libdbm.ugf.constraints.Label;
import com.libdbm.ugf.features.*;
import com.libdbm.ugf.lexer.Node;
import java.util.*;
import java.util.function.UnaryOperator;

/**
 * A chart state: a production with a dot, spanning {@code origin} to {@code end}.
 *
 * <p>States with equal {@link #key} at the same end node are equivalent for every future operation
 * (PAR-2, S-P9): the key holds the variable bindings of this use of the production (S-F5) and the
 * bindings of exactly those labels the production's constraints read, up to renaming of the
 * variables renamed apart when a constituent completes. Those variables occur nowhere else, so the
 * names carry no information, and comparing them would make every trip round a nullable cycle a new
 * state. Of equivalent states only the cheapest is kept; equally cheap ones become further {@link
 * #links} (packed derivations) and are never advanced separately.
 */
final class State implements Child {

  final Production production;
  final int dot;
  final Node origin;
  final Node end;

  /** Variable bindings of this use of the production (S-F5). */
  final Bindings bindings;

  final Map<String, Label> labels;

  /** Offset of the first token consumed, or -1 while none has been. */
  final int start;

  final List<Link> links = new ArrayList<>();

  /**
   * For a complete state, the constituent's features: left-hand features under the bindings,
   * renamed apart.
   */
  Structure features;

  /**
   * For a complete auxiliary state, the structures that its features share through variables. Its
   * elements stand in the enclosing production (S-G4), so what they link stays linked there.
   */
  Bindings cells = Bindings.EMPTY;

  /** Total penalty: children, tokens, and for a complete state its own constraints and cost. */
  long penalty;

  /** For a complete state, the penalty of its own constraints plus its production cost. */
  long own;

  /**
   * The text of the tokens consumed so far, or null where no constraint can tell derivations of
   * equal span apart by it.
   */
  final Text text;

  boolean superseded;

  /** When the state was created, to order equally cheap states on the agenda. */
  long order;

  State(
      final Production production,
      final int dot,
      final Node origin,
      final Node end,
      final Bindings bindings,
      final Map<String, Label> labels,
      final int start,
      final long penalty,
      final Text text) {
    this.production = production;
    this.dot = dot;
    this.origin = origin;
    this.end = end;
    this.bindings = bindings;
    this.labels = Map.copyOf(labels);
    this.start = start;
    this.penalty = penalty;
    this.text = text;
  }

  /**
   * The state's identity. Canonically, the production's own variables are kept by name (in sorted
   * order), each value and each visible label is fully substituted, and renamed-apart variables
   * (whose names contain {@code '}) are numbered by first occurrence, which preserves which of them
   * are shared. Renamed-apart variables that no production variable or label reaches cannot affect
   * this use of the production and are left out. While elements remain, and in an auxiliary
   * production, a variable that holds a structure and is reached in more than one place is numbered
   * too, and {@link Key#cells} holds its value, since unifying one occurrence would change the
   * others. With {@code canonical} false the raw bindings are compared, for testing.
   *
   * @param staggered true if constituents with this origin and end can start at different offsets,
   *     which their text and position depend on (S-C7, S-C9)
   */
  Key key(final boolean canonical, final boolean staggered) {
    final var first = staggered ? start : -1;
    if (!canonical || plain()) {
      return new Key(
          production.id(), dot, origin.id(), first, bindings.values(), labels, null, text);
    }
    final var own = new TreeSet<>(bindings.values().keySet());
    own.removeIf(name -> name.indexOf('\'') >= 0);
    final var finished = complete() && !production.auxiliary();
    // Once nothing can be added, exactly what the constraints read (S-C11).
    final var visible = new TreeMap<String, Label>();
    labels.forEach(
        (name, label) ->
            visible.put(
                name, finished ? new Label(label.resolve(bindings), Structure.EMPTY) : label));
    final var values = new ArrayList<Value>();
    own.forEach(name -> values.add(new Variable(name)));
    visible.values().forEach(label -> values.add(label.value()));
    final var linked =
        finished
            ? new Unifier.Linked(
                values.stream().map(value -> Unifier.substitute(value, bindings)).toList(),
                Bindings.EMPTY)
            : Unifier.link(values, bindings);
    final var names = new ArrayList<String>();
    final var numbers = new HashMap<String, Variable>();
    final UnaryOperator<Variable> number =
        variable -> {
          final var name = variable.name();
          if (name.indexOf('\'') < 0 && linked.cells().get(name) == null) {
            return variable;
          }
          return numbers.computeIfAbsent(
              name,
              key -> {
                names.add(key);
                return new Variable("'" + (names.size() - 1));
              });
        };
    final var renamed =
        linked.values().stream().map(value -> Values.rename(value, number)).iterator();
    final var bound = new HashMap<String, Value>();
    own.forEach(name -> bound.put(name, renamed.next()));
    final var read = new HashMap<String, Label>();
    visible.forEach(
        (name, label) -> read.put(name, new Label((Binding) renamed.next(), label.open())));
    final var cells = linked.cells().isEmpty() ? null : new ArrayList<Value>();
    if (cells != null) {
      // Renaming a cell can number further variables, which then follow.
      for (var index = 0; index < names.size(); index++) {
        final var cell = linked.cells().get(names.get(index));
        cells.add(cell == null ? null : Values.rename(cell, number));
      }
    }
    return new Key(production.id(), dot, origin.id(), first, bound, read, cells, text);
  }

  /**
   * True if the raw bindings are already canonical: no label is visible, no binding is for a
   * renamed-apart variable, and no bound value contains a variable to substitute or rename.
   */
  private boolean plain() {
    if (!labels.isEmpty()) {
      return false;
    }
    for (final var entry : bindings.values().entrySet()) {
      if (entry.getKey().indexOf('\'') >= 0 || !Values.ground(entry.getValue())) {
        return false;
      }
    }
    return true;
  }

  boolean complete() {
    return dot == production.rhs().size();
  }

  Element next() {
    return production.rhs().get(dot);
  }

  String symbol() {
    return production.symbol();
  }

  /**
   * Identity for merging, within one end node.
   *
   * @param cells the values of the numbered variables, in order, if any of them holds a structure
   *     that is reached in more than one place; null for an unbound one. Null if there is no such
   *     structure
   */
  record Key(
      int production,
      int dot,
      int origin,
      int start,
      Map<String, Value> bindings,
      Map<String, Label> labels,
      List<Value> cells,
      Text text) {}

  /**
   * One derivation of this state: {@code previous} is the state with the dot one place earlier, and
   * {@code child} is the token or completed state it was advanced over. A predicted state has no
   * links.
   */
  record Link(State previous, Child child) {}
}
