package com.libdbm.ugf.parser;

import com.libdbm.ugf.compiler.Element;
import com.libdbm.ugf.compiler.Production;
import com.libdbm.ugf.features.Structure;
import com.libdbm.ugf.lexer.Edge;
import com.libdbm.ugf.lexer.Graph;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

/**
 * Chooses among the packed derivations of a finished chart and builds the selected tree (S-P3,
 * S-P4, S-P8). Every traversal uses an explicit stack, so deep derivations cannot exhaust the
 * thread stack. Not thread-safe; a session creates one per parse.
 */
final class ForestSelector {

  /**
   * The candidate derivations of each state resolved so far: those no other derivation of the state
   * precedes whatever follows it (S-P3). They differ only where one key is a proper prefix of
   * another, so what follows decides between them.
   */
  private final Map<State, List<Best>> memo = new IdentityHashMap<>();

  /** Results for states on a cycle, each with the condition under which it holds. */
  private final Map<State, List<Resolved>> cyclic = new IdentityHashMap<>();

  /**
   * The most work spent on results that hold only under a condition. Their number can be
   * exponential in the size of a cycle, so past this the derivations on cycles are limited to those
   * that {@link #order} allows.
   */
  static final int WORK = 2_000_000;

  private int work;

  /**
   * Null until {@link #WORK} is spent. Then the place of each state on a cycle in an order in which
   * every state has a derivation from earlier ones, and only such derivations are considered.
   */
  private Map<State, Integer> order;

  /** The cycle, if any, that each state is on, set with {@link #order}. */
  private final Map<State, Integer> cycles = new IdentityHashMap<>();

  /** States whose best derivation is being resolved, to skip cyclic derivations. */
  private final Set<State> active = Collections.newSetFromMap(new IdentityHashMap<>());

  private final BooleanSupplier halted;
  private final BooleanSupplier grow;
  private final Graph graph;
  private final boolean grouped;

  /** Each token's place in the full S-P3 token order, computed on first use. */
  private Map<Edge, Long> ranks;

  /** Each token's place in the S-P3 order without its last rule, declaration or caller order. */
  private Map<Edge, Long> classes;

  /** True if only the last S-P3 rule chose among the root candidates. */
  private boolean split;

  /** The chosen root derivation. */
  private Best selected;

  /**
   * @param graph the token graph the derivations were parsed from
   * @param grouped true if the grammar has groups or repetition; without them a production fixes
   *     which element each child fills, so positions need no comparison
   * @param halted true when the parse must stop; checked as selection and tree building proceed
   * @param grow counts one tree node; false when the tree limit is exceeded
   */
  ForestSelector(
      final Graph graph,
      final boolean grouped,
      final BooleanSupplier halted,
      final BooleanSupplier grow) {
    this.graph = graph;
    this.grouped = grouped;
    this.halted = halted;
    this.grow = grow;
  }

  /** The full S-P3 order, ending with declaration or caller order. */
  private static int compare(final Best a, final Best b) {
    final var result = coarse(a, b);
    return result != 0 ? result : a.tokens().compareTo(b.tokens());
  }

  /**
   * Pre-order productions first, then constituent ends, then token categories and state stacks
   * (S-P3), then the positions of the elements filled, but not the last rule.
   */
  private static int coarse(final Best a, final Best b) {
    var result = a.productions().compareTo(b.productions());
    if (result == 0) {
      result = a.ends().compareTo(b.ends());
    }
    if (result == 0) {
      result = a.classes().compareTo(b.classes());
    }
    return result != 0 ? result : a.positions().compareTo(b.positions());
  }

  /**
   * The S-P3 token order without its last rule: category (none first), then the state stack the
   * token leads to, compared from the bottom. Strings compare by code point.
   */
  private static int order(final Edge a, final Edge b) {
    if (!Objects.equals(a.category(), b.category())) {
      if (a.category() == null || b.category() == null) {
        return a.category() == null ? -1 : 1;
      }
      return text(a.category(), b.category());
    }
    final var mine = a.to().states();
    final var theirs = b.to().states();
    for (var i = 0; i < Math.min(mine.size(), theirs.size()); i++) {
      final var result = text(mine.get(i), theirs.get(i));
      if (result != 0) {
        return result;
      }
    }
    return Integer.compare(mine.size(), theirs.size());
  }

  /** Code point order; a proper prefix comes first. */
  private static int text(final String a, final String b) {
    var i = 0;
    var j = 0;
    while (i < a.length() && j < b.length()) {
      final var x = a.codePointAt(i);
      final var y = b.codePointAt(j);
      if (x != y) {
        return Integer.compare(x, y);
      }
      i += Character.charCount(x);
      j += Character.charCount(y);
    }
    return Boolean.compare(i < a.length(), j < b.length());
  }

  /**
   * Ranks every token in the S-P3 order. The last rule prefers the earlier of tokens leaving the
   * same node, which the lexer emits in declaration order and caller sources in the caller's order.
   */
  private void rank() {
    final var positions = new IdentityHashMap<Edge, Integer>();
    for (final var node : graph.nodes()) {
      final var outgoing = graph.edges(node);
      for (var i = 0; i < outgoing.size(); i++) {
        positions.put(outgoing.get(i), i);
      }
    }
    final var edges = new ArrayList<>(graph.edges());
    final Comparator<Edge> full =
        ((Comparator<Edge>) ForestSelector::order).thenComparing(positions::get);
    edges.sort(full);
    ranks = new IdentityHashMap<>();
    classes = new IdentityHashMap<>();
    var rank = -1L;
    var klass = -1L;
    Edge last = null;
    for (final var current : edges) {
      if (last == null || full.compare(last, current) != 0) {
        rank++;
      }
      if (last == null || order(last, current) != 0) {
        klass++;
      }
      ranks.put(current, rank);
      classes.put(current, klass);
      last = current;
    }
  }

  /**
   * True if only the last S-P3 rule chose the selected derivation among the root candidates, or
   * chose a derivation inside it.
   */
  boolean tied() {
    return split || selected.tied();
  }

  /**
   * How {@code a} and {@code b} are ordered whatever follows them: negative or positive if one
   * precedes the other for every continuation, {@link #EQUAL} if their keys are equal, and {@link
   * #OPEN} if a continuation decides. {@code last} is set when only the last S-P3 rule decides.
   */
  private static int dominance(final Best a, final Best b, final boolean[] last) {
    final var mine =
        new Sequence[] {a.productions(), a.ends(), a.classes(), a.positions(), a.tokens()};
    final var theirs =
        new Sequence[] {b.productions(), b.ends(), b.classes(), b.positions(), b.tokens()};
    for (var i = 0; i < mine.length; i++) {
      final var result = mine[i].differ(theirs[i]);
      if (result != 0) {
        last[0] = i == mine.length - 1;
        return result;
      }
      if (mine[i].size() != theirs[i].size()) {
        return OPEN;
      }
    }
    return EQUAL;
  }

  private static final int EQUAL = 0;
  private static final int OPEN = Integer.MAX_VALUE;

  /** Adds {@code candidate} to {@code pool}, keeping only derivations no other one precedes. */
  private static void offer(final List<Best> pool, final Best candidate) {
    final var last = new boolean[1];
    var current = candidate;
    for (var i = 0; i < pool.size(); i++) {
      last[0] = false;
      final var result = dominance(current, pool.get(i), last);
      if (result == EQUAL) {
        return;
      }
      if (result == OPEN) {
        continue;
      }
      if (result > 0) {
        // Only declaration or caller order put the existing derivation first.
        if (last[0]) {
          pool.set(i, pool.get(i).tie());
        }
        return;
      }
      pool.remove(i--);
      if (last[0]) {
        current = current.tie();
      }
    }
    pool.add(current);
  }

  /**
   * A named lexical token is a node with one leaf; an anonymous or caller token is a leaf (S-P8).
   */
  private static ParseTree token(final Edge edge, final Element element) {
    final var leaf =
        new ParseTree.Leaf(
            edge.text(),
            edge.start(),
            edge.end(),
            element instanceof Element.Symbol ? Structure.EMPTY : edge.features());
    if (element instanceof Element.Symbol symbol) {
      return new ParseTree.Node(
          edge.category(),
          symbol.label(),
          List.of(leaf),
          edge.features(),
          edge.start(),
          edge.end());
    }
    return leaf;
  }

  /**
   * Chooses the derivation that comes first among the candidates of the tied roots (S-P3). Nothing
   * follows a root, so a proper prefix comes first. Returns its root.
   */
  State choose(final List<State> tied) {
    State chosen = null;
    final var all = new ArrayList<Best>();
    for (final var root : tied) {
      for (final var candidate : candidates(root)) {
        all.add(candidate);
        if (selected == null || compare(candidate, selected) < 0) {
          selected = candidate;
          chosen = root;
        }
      }
    }
    for (final var other : all) {
      if (coarse(other, selected) == 0 && compare(other, selected) != 0) {
        split = true;
      }
    }
    return chosen;
  }

  /** The tree of the selected derivation of {@code chosen}, whose production is the root. */
  ParseTree tree(final State chosen) {
    return build(chosen, selected);
  }

  /**
   * The candidate derivations of {@code state}. Nullable recursion makes the packed derivations
   * cyclic; a link that leads back into a state still being resolved ({@code active}) is skipped,
   * which is safe because a cyclic derivation is never cheaper (S-P9). An explicit stack replaces
   * recursion, visiting links and their parts in the same order, so deep derivations cannot exhaust
   * the stack.
   *
   * <p>A result found while a link was skipped depends on the states then active: resolved from
   * elsewhere in the cycle, the same state has other derivations. Such a result is kept with that
   * condition ({@link Resolved}) and reused only where it holds.
   *
   * <p>If that takes too much work, the result is still a derivation that covers the same input at
   * the same penalty, but S-P3 can prefer another, and the result can miss that it is ambiguous.
   */
  List<Best> candidates(final State state) {
    if (order == null) {
      final var exact = search(state);
      if (exact != null) {
        return exact;
      }
      active.clear();
      cyclic.clear();
      order = new IdentityHashMap<>();
    }
    arrange(state);
    return search(state);
  }

  /** The candidates of {@code state}, or null when {@link #WORK} runs out. */
  private List<Best> search(final State state) {
    final var known = resolved(state);
    if (known != null) {
      return known.candidates();
    }
    final var stack = new ArrayDeque<Selection>();
    active.add(state);
    stack.push(new Selection(state));
    while (true) {
      if (halted.getAsBoolean()) {
        throw new Exhausted();
      }
      if (order == null && work > WORK) {
        return null;
      }
      final var frame = stack.peek();
      if (frame.index == frame.state.links.size()) {
        stack.pop();
        active.remove(frame.state);
        final var result = frame.finish();
        if (result.unconditional()) {
          memo.put(frame.state, result.candidates());
        } else {
          cyclic.computeIfAbsent(frame.state, key -> new ArrayList<>()).add(result);
          work += result.visited().size() + result.skipped().size();
        }
        if (stack.isEmpty()) {
          return result.candidates();
        }
        stack.peek().accept(result);
        continue;
      }
      final var link = frame.state.links.get(frame.index);
      if (order != null && !allowed(frame.state, link)) {
        frame.advance();
        continue;
      }
      if (active.contains(link.previous())) {
        frame.skip(link.previous());
        continue;
      }
      if (link.child() instanceof State constituent && active.contains(constituent)) {
        frame.skip(constituent);
        continue;
      }
      if (frame.previous == null && !resolve(link.previous(), frame, stack)) {
        continue;
      }
      final var previous = frame.previous;
      switch (link.child()) {
        case State constituent -> {
          if (frame.inner == null && !resolve(constituent, frame, stack)) {
            continue;
          }
          final var inner = frame.inner;
          if (!previous.isEmpty() && !inner.isEmpty()) {
            frame.derivations++;
          }
          for (final var before : previous) {
            var productions = before.productions();
            var ends = before.ends();
            var positions = before.positions();
            if (!constituent.production.auxiliary()) {
              productions = productions.then(constituent.production.id());
              ends = ends.then(constituent.end.offset());
              positions = place(positions, link);
            }
            for (final var child : inner) {
              offer(
                  frame.pool,
                  new Best(
                      link,
                      before,
                      child,
                      productions.then(child.productions()),
                      ends.then(child.ends()),
                      before.classes().then(child.classes()),
                      positions.then(child.positions()),
                      before.tokens().then(child.tokens()),
                      before.tied() || child.tied(),
                      false,
                      before.ambiguous() || child.ambiguous()));
            }
          }
        }
        case Child.Token(var edge) -> {
          if (ranks == null) {
            rank();
          }
          if (!previous.isEmpty()) {
            frame.derivations++;
          }
          for (final var before : previous) {
            offer(
                frame.pool,
                new Best(
                    link,
                    before,
                    null,
                    before.productions(),
                    before.ends().then(edge.end()),
                    before.classes().then(classes.get(edge)),
                    place(before.positions(), link),
                    before.tokens().then(ranks.get(edge)),
                    before.tied(),
                    false,
                    before.ambiguous()));
          }
        }
      }
      frame.advance();
    }
  }

  /** {@code positions} followed by that of the element that {@code link}'s child fills (S-P3). */
  private Sequence place(final Sequence positions, final State.Link link) {
    final var previous = link.previous();
    return grouped ? positions.then(previous.production.positions().get(previous.dot)) : positions;
  }

  /**
   * Gives {@code frame} the result for a part of its link if one is known, or else pushes the part
   * to be resolved and returns false.
   */
  private boolean resolve(
      final State part, final Selection frame, final ArrayDeque<Selection> stack) {
    final var known = resolved(part);
    if (known != null) {
      frame.accept(known);
      return true;
    }
    active.add(part);
    stack.push(new Selection(part));
    return false;
  }

  /** Whether {@code link} builds {@code state} only from parts that come before it. */
  private boolean allowed(final State state, final State.Link link) {
    return before(link.previous(), state)
        && !(link.child() instanceof State constituent && !before(constituent, state));
  }

  private boolean before(final State part, final State state) {
    return !cycles.get(part).equals(cycles.get(state)) || order.get(part) < order.get(state);
  }

  private static List<State> parts(final State.Link link) {
    return link.child() instanceof State constituent
        ? List.of(link.previous(), constituent)
        : List.of(link.previous());
  }

  /**
   * Finds the cycles among the states that {@code root} is built from (Tarjan's strongly connected
   * components, with an explicit stack) and orders the states of each.
   */
  private void arrange(final State root) {
    if (cycles.containsKey(root)) {
      return;
    }
    final var numbers = new IdentityHashMap<State, Integer>();
    final var lows = new IdentityHashMap<State, Integer>();
    final var open = new ArrayDeque<State>();
    final var stack = new ArrayDeque<State>();
    final var pending = new IdentityHashMap<State, Iterator<State>>();
    stack.push(root);
    while (!stack.isEmpty()) {
      if (halted.getAsBoolean()) {
        throw new Exhausted();
      }
      final var state = stack.peek();
      if (!numbers.containsKey(state)) {
        numbers.put(state, numbers.size());
        lows.put(state, numbers.get(state));
        open.push(state);
        pending.put(state, state.links.stream().flatMap(link -> parts(link).stream()).iterator());
      }
      final var parts = pending.get(state);
      if (parts.hasNext()) {
        final var part = parts.next();
        if (!numbers.containsKey(part) && !cycles.containsKey(part)) {
          stack.push(part);
        } else if (!cycles.containsKey(part)) {
          lows.merge(state, numbers.get(part), Math::min);
        }
        continue;
      }
      stack.pop();
      if (!stack.isEmpty()) {
        lows.merge(stack.peek(), lows.get(state), Math::min);
      }
      if (lows.get(state).equals(numbers.get(state))) {
        final var members = new ArrayList<State>();
        final var number = cycles.size();
        do {
          members.add(open.peek());
          cycles.put(open.peek(), number);
        } while (open.pop() != state);
        sort(members);
      }
    }
  }

  /** Orders the states of one cycle, each after all the parts of one of its links. */
  private void sort(final List<State> members) {
    final var waiting = new IdentityHashMap<State, List<Wait>>();
    final var ready = new ArrayDeque<State>();
    final var inside = Collections.<State>newSetFromMap(new IdentityHashMap<>());
    inside.addAll(members);
    for (final var state : members) {
      if (state.links.isEmpty()) {
        ready.add(state);
      }
      for (final var link : state.links) {
        final var inner = parts(link).stream().filter(inside::contains).toList();
        final var wait = new Wait(state, inner.size());
        inner.forEach(part -> waiting.computeIfAbsent(part, key -> new ArrayList<>()).add(wait));
        if (inner.isEmpty()) {
          ready.add(state);
        }
      }
    }
    while (!ready.isEmpty()) {
      final var state = ready.remove();
      if (order.putIfAbsent(state, order.size()) != null) {
        continue;
      }
      for (final var wait : waiting.getOrDefault(state, List.of())) {
        if (--wait.count == 0) {
          ready.add(wait.state);
        }
      }
    }
  }

  /** The known result for {@code state} that holds for the active states, or {@code null}. */
  private Resolved resolved(final State state) {
    final var known = memo.get(state);
    if (known != null) {
      return new Resolved(known, Set.of(), Set.of());
    }
    for (final var candidate : cyclic.getOrDefault(state, List.of())) {
      work++;
      if (active.containsAll(candidate.skipped())
          && Collections.disjoint(candidate.visited(), active)) {
        return candidate;
      }
    }
    return null;
  }

  /**
   * True if any state on the chosen derivation has more than one equally cheap derivation (S-P4).
   */
  boolean ambiguous() {
    return selected.ambiguous();
  }

  /**
   * Reports each constituent on the chosen derivation that has more than one equally cheap
   * derivation, once per symbol and span; a tie inside an auxiliary node is attributed to the
   * nearest real symbol above it.
   */
  void ties(
      final State chosen,
      final Production root,
      final BiConsumer<String, ParseDiagnostics.Span> report) {
    final var stack = new ArrayDeque<Visit>();
    stack.push(new Visit(chosen, selected, chosen));
    final var seen = new HashSet<String>();
    // A part is visited once for each owner that its ties would be attributed to.
    final var visited = new IdentityHashMap<Best, Set<State>>();
    while (!stack.isEmpty()) {
      if (halted.getAsBoolean()) {
        throw new Exhausted();
      }
      final var visit = stack.pop();
      final var state = visit.state();
      final var best = visit.best();
      if (!best.ambiguous()
          || !visited
              .computeIfAbsent(best, key -> Collections.newSetFromMap(new IdentityHashMap<>()))
              .add(visit.owner())) {
        continue;
      }
      final var owner = state.production.auxiliary() ? visit.owner() : state;
      if (best.several() && state.complete() && owner.production != root) {
        final var start = owner.start >= 0 ? owner.start : owner.origin.offset();
        if (seen.add(owner.symbol() + "@" + start + ":" + owner.end.offset())) {
          report.accept(
              owner.symbol(),
              new ParseDiagnostics.Span(owner.origin.id(), start, owner.end.offset()));
        }
      }
      final var link = best.link();
      if (link != null) {
        stack.push(new Visit(link.previous(), best.previous(), visit.owner()));
        if (link.child() instanceof State constituent) {
          stack.push(new Visit(constituent, best.inner(), owner));
        }
      }
    }
  }

  /**
   * The tree of the one child of {@code root}, the auxiliary root. Every other auxiliary
   * constituent adds its children to the node around it (S-P8), which takes linear time however
   * deep a repetition nests. An explicit stack replaces recursion, so deep trees cannot exhaust the
   * stack.
   */
  private ParseTree build(final State root, final Best best) {
    final var stack = new ArrayDeque<Construction>();
    stack.push(new Construction(root, null, path(best), new ArrayList<>()));
    while (true) {
      final var frame = stack.peek();
      if (frame.index == frame.path.size()) {
        stack.pop();
        if (stack.isEmpty()) {
          return frame.children.getFirst();
        }
        if (!frame.state.production.auxiliary()) {
          stack.peek().children.add(frame.finish());
        }
        continue;
      }
      if (halted.getAsBoolean() || !grow.getAsBoolean()) {
        throw new Exhausted();
      }
      final var element = frame.state.production.rhs().get(frame.index);
      final var step = frame.path.get(frame.index++);
      switch (step.link().child()) {
        case State constituent ->
            stack.push(
                new Construction(
                    constituent,
                    element.label(),
                    path(step.inner()),
                    constituent.production.auxiliary() ? frame.children : new ArrayList<>()));
        case Child.Token(var edge) -> frame.children.add(token(edge, element));
      }
    }
  }

  /** The steps of a derivation, one per right-hand-side element, in order. */
  private static List<Best> path(final Best best) {
    final var path = new ArrayList<Best>();
    for (var current = best;
        current != null && current.link() != null;
        current = current.previous()) {
      path.add(current);
    }
    Collections.reverse(path);
    return path;
  }

  /**
   * A candidate derivation of a state: its last link, the derivations it extends (of the link's
   * previous state, and of its child constituent, if any) and the keys that order derivations
   * (S-P3). {@code tied} is true if only the last S-P3 rule chose it, and {@code several} if the
   * state has more than one link that yields a derivation (S-P4). {@code ambiguous} is true if that
   * holds for this state or any part of the derivation.
   */
  private record Best(
      State.Link link,
      Best previous,
      Best inner,
      Sequence productions,
      Sequence ends,
      Sequence classes,
      Sequence positions,
      Sequence tokens,
      boolean tied,
      boolean several,
      boolean ambiguous) {
    private static final Best EMPTY =
        new Best(
            null,
            null,
            null,
            Sequence.EMPTY,
            Sequence.EMPTY,
            Sequence.EMPTY,
            Sequence.EMPTY,
            Sequence.EMPTY,
            false,
            false,
            false);

    /** This derivation, marked as chosen by the last S-P3 rule. */
    private Best tie() {
      return new Best(
          link,
          previous,
          inner,
          productions,
          ends,
          classes,
          positions,
          tokens,
          true,
          several,
          ambiguous);
    }

    /** This derivation, marked as one of several packed derivations of its state. */
    private Best packed() {
      return new Best(
          link, previous, inner, productions, ends, classes, positions, tokens, tied, true, true);
    }
  }

  /** A link of {@code state} with {@code count} parts on the same cycle not yet ordered. */
  private static final class Wait {
    private final State state;
    private int count;

    Wait(final State state, final int count) {
      this.state = state;
      this.count = count;
    }
  }

  /** A state on a derivation, its chosen candidate, and the nearest real symbol above it. */
  private record Visit(State state, Best best, State owner) {}

  /**
   * The candidates of a state, and when they hold: resolving the state again gives the same result
   * if every state in {@code skipped} is active and none in {@code visited} is.
   *
   * @param candidates the candidates; none if every link was skipped
   * @param skipped the active states that a skipped link led back to
   * @param visited the states on a cycle that were resolved on the way, including this one; empty
   *     if no link was skipped, and then the result always holds
   */
  private record Resolved(List<Best> candidates, Set<State> skipped, Set<State> visited) {
    boolean unconditional() {
      return visited.isEmpty();
    }
  }

  /**
   * A state whose candidates are being collected: the next link, the results resolved for that
   * link's parts so far, and the candidates so far.
   */
  private static final class Selection {
    private final State state;
    private final List<Best> pool = new ArrayList<>();
    private Set<State> skipped = Set.of();
    private Set<State> visited = Set.of();
    private int index;
    private List<Best> previous;
    private List<Best> inner;

    /** The links that yielded a derivation. */
    private int derivations;

    Selection(final State state) {
      this.state = state;
    }

    private static Set<State> union(final Set<State> first, final Set<State> second) {
      final Set<State> union = Collections.newSetFromMap(new IdentityHashMap<>());
      union.addAll(first);
      union.addAll(second);
      return union;
    }

    void advance() {
      index++;
      previous = null;
      inner = null;
    }

    /** Skips the current link, which leads back to {@code target}. */
    void skip(final State target) {
      skipped = union(skipped, Set.of(target));
      advance();
    }

    /** Takes the result of the next part of the current link. */
    void accept(final Resolved result) {
      // With nothing skipped above it, the result's cycle does not reach this state.
      if (!result.skipped().isEmpty()) {
        skipped = union(skipped, result.skipped());
        visited = union(visited, result.visited());
      }
      if (previous == null) {
        previous = result.candidates();
      } else {
        inner = result.candidates();
      }
    }

    Resolved finish() {
      if (state.links.isEmpty()) {
        return new Resolved(List.of(Best.EMPTY), Set.of(), Set.of());
      }
      final var candidates =
          derivations > 1 ? pool.stream().map(Best::packed).toList() : List.copyOf(pool);
      if (skipped.isEmpty()) {
        return new Resolved(candidates, Set.of(), Set.of());
      }
      skipped.remove(state);
      return new Resolved(candidates, skipped, union(visited, Set.of(state)));
    }
  }

  /** Ends selection or tree building when the budget is spent; the session catches it. */
  static final class Exhausted extends RuntimeException {
    Exhausted() {
      super(null, null, false, false);
    }
  }

  /** A state whose tree is being built: its chosen steps and the children built so far. */
  private static final class Construction {
    private final State state;
    private final String label;
    private final List<Best> path;

    /** The children, shared with the enclosing node if the state is auxiliary. */
    private final List<ParseTree> children;

    private int index;

    Construction(
        final State state,
        final String label,
        final List<Best> path,
        final List<ParseTree> children) {
      this.state = state;
      this.label = label;
      this.path = path;
      this.children = children;
    }

    ParseTree finish() {
      final var start = state.start >= 0 ? state.start : state.origin.offset();
      return new ParseTree.Node(
          state.symbol(),
          label,
          children,
          state.features,
          start,
          state.start >= 0 ? state.end.offset() : start);
    }
  }
}
