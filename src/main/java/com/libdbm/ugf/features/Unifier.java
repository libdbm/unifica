package com.libdbm.ugf.features;

import com.libdbm.ugf.ErrorDetails;
import com.libdbm.ugf.Result;
import java.util.*;

/**
 * Implements unification for feature values. Unification finds the most general value that both
 * inputs subsume.
 *
 * <p>Every entry point shares one implementation and returns the unified value with all bound
 * variables substituted, together with the resulting {@link Bindings} (S-F1). A failure carries the
 * reason in its {@link ErrorDetails}.
 *
 * <p>Unification runs in two passes, both iterative so that deeply nested structures cannot
 * overflow the stack: {@link #bind} walks pairs of values with an explicit work stack and records
 * variable bindings, then {@link #build} constructs the merged, fully substituted result bottom-up.
 */
public final class Unifier {

  private static final String MISMATCH = "unification.mismatch";
  private static final String OCCURS = "unification.occurs";

  /** The most characters of a value to put in a message. */
  private static final int SIZE = 200;

  private Unifier() {}

  /** Unifies two values under {@code bindings}. */
  public static Result<Unification<Value>, ErrorDetails> unify(
      final Value left, final Value right, final Bindings bindings) {
    final var working = new HashMap<>(bindings.values());
    final var failure = bind(left, right, working);
    if (failure != null) {
      return Result.failure(failure);
    }
    return Result.success(new Unification<>(build(left, right, working), new Bindings(working)));
  }

  /** Returns {@code value} with every variable bound in {@code bindings} substituted. */
  public static Value substitute(final Value value, final Bindings bindings) {
    return build(value, null, bindings.values());
  }

  /**
   * What {@code left} and {@code right} have in common once unified, with their variables in place:
   * where either has a variable the result has one, so substituting later bindings also shows what
   * they add (S-C11). Assumes that the two unify.
   */
  public static Structure join(final Structure left, final Structure right) {
    return (Structure) build(left, right, Map.of());
  }

  /**
   * {@code values} with every bound variable substituted, except those that hold a structure and
   * are reached in more than one place. Those stay, and {@link Linked#cells} gives their values, so
   * that unifying one occurrence still changes the others.
   */
  public static Linked link(final List<Value> values, final Bindings bindings) {
    final var names = shared(values, bindings);
    final var rest = names.isEmpty() ? bindings.values() : new HashMap<>(bindings.values());
    final var cells = new HashMap<String, Value>();
    if (!names.isEmpty()) {
      rest.keySet().removeAll(names);
      names.forEach(name -> cells.put(name, build(bindings.get(name), null, rest)));
    }
    return new Linked(
        values.stream().map(value -> build(value, null, rest)).toList(), new Bindings(cells));
  }

  /** Substituted values, and the values of the variables left in them because they are shared. */
  public record Linked(List<Value> values, Bindings cells) {}

  /**
   * The variables that hold a structure and are reached from {@code values} in more than one place.
   */
  private static Set<String> shared(final List<Value> values, final Bindings bindings) {
    final var counts = new HashMap<String, Integer>();
    // A structure is entered at most twice: that is enough to count what it reaches as shared.
    final var entered = new IdentityHashMap<Structure, Integer>();
    final var stack = new ArrayDeque<>(values);
    while (!stack.isEmpty()) {
      final var value = stack.pop();
      final var structure = features(deref(value, bindings.values()));
      if (structure == null) {
        continue;
      }
      final var variable = last(value, bindings.values());
      final var again =
          variable != null
              ? counts.merge(variable.name(), 1, Integer::sum) > 1
              : entered.merge(structure, 1, Integer::sum) > 2;
      if (!again && !structure.ground()) {
        structure.keys().forEach(key -> stack.push(structure.get(key)));
      }
    }
    counts.values().removeIf(count -> count < 2);
    return counts.keySet();
  }

  /** Unifies two feature structures under {@code bindings}. */
  public static Result<Unification<Structure>, ErrorDetails> unify(
      final Structure left, final Structure right, final Bindings bindings) {
    return unify((Value) left, right, bindings)
        .map(
            unification ->
                new Unification<>((Structure) unification.value(), unification.bindings()));
  }

  /**
   * First pass: unifies {@code left} with {@code right}, adding variable bindings to {@code
   * bindings}. Returns {@code null} on success, or the reason for failure.
   *
   * <p>A variable bound to a structure that then unifies with another structure is bound to the two
   * merged, so what each use adds is in force for the next (S-F5) and the order of uses does not
   * matter. A pair of structures is entered once however often it recurs, so structures that share
   * parts take time polynomial in their distinct parts.
   */
  private static ErrorDetails bind(
      final Value left, final Value right, final Map<String, Value> bindings) {
    final var stack = new ArrayDeque<Pair>();
    stack.push(new Pair(left, right, ""));
    final var entered = new HashSet<Parts>();
    while (!stack.isEmpty()) {
      final var pair = stack.pop();
      if (pair.left() == null || pair.right() == null) {
        return failure(
            MISMATCH, pair.path(), "Cannot unify null: " + pair.left() + " vs " + pair.right());
      }
      final var first = deref(pair.left(), bindings);
      final var second = deref(pair.right(), bindings);

      if (first instanceof Variable(String a) && second instanceof Variable(String b)) {
        if (!a.equals(b)) {
          bindings.put(a, second);
        }
      } else if (first instanceof Variable variable) {
        if (occurs(variable, second, bindings)) {
          return failure(
              OCCURS,
              pair.path(),
              "Occurs check failed: " + variable + " occurs in " + Values.display(second, SIZE));
        }
        bindings.put(variable.name(), cell(pair.right(), second, bindings));
      } else if (second instanceof Variable variable) {
        if (occurs(variable, first, bindings)) {
          return failure(
              OCCURS,
              pair.path(),
              "Occurs check failed: " + variable + " occurs in " + Values.display(first, SIZE));
        }
        bindings.put(variable.name(), cell(pair.left(), first, bindings));
      } else if (first.isAtomic() && second.isAtomic()) {
        // Value equality: numbers compare by mathematical value (S-F4), and a string never
        // equals a number or boolean with the same display.
        if (!first.equals(second)) {
          return failure(MISMATCH, pair.path(), "Values don't match: " + first + " vs " + second);
        }
      } else {
        final var a = features(first);
        final var b = features(second);
        if (a == null || b == null) {
          return failure(
              MISMATCH,
              pair.path(),
              String.format(
                  "Type mismatch: %s vs %s",
                  first.getClass().getSimpleName(), second.getClass().getSimpleName()));
        }
        if (!merge(pair, first, second, bindings)) {
          return failure(
              OCCURS,
              pair.path(),
              "Occurs check failed: "
                  + Values.display(pair.left(), SIZE)
                  + " and "
                  + Values.display(pair.right(), SIZE)
                  + " are cyclic");
        }
        // Identical structures are still entered if they are not ground: a feature path in one does
        // not unify, with itself or with an equal copy.
        if (a == b && a.ground() || !entered.add(new Parts(a, b))) {
          continue;
        }
        for (final var key : a.keys()) {
          if (b.has(key)) {
            stack.push(
                new Pair(
                    a.get(key), b.get(key), pair.path().isEmpty() ? key : pair.path() + "." + key));
          }
        }
      }
    }
    return null;
  }

  /**
   * Rebinds the variables that led to {@code first} and {@code second}, which both carry features,
   * to the two merged, and makes them one variable if there are two. Variables inside the
   * structures stay variables. Returns false if the result would contain itself (S-F3).
   */
  private static boolean merge(
      final Pair pair, final Value first, final Value second, final Map<String, Value> bindings) {
    final var mine = last(pair.left(), bindings);
    final var theirs = last(pair.right(), bindings);
    if (mine == null && theirs == null || mine != null && mine.equals(theirs)) {
      return true;
    }
    final var variable = mine == null ? theirs : mine;
    final var held = mine == null ? second : first;
    final var value = build(held, mine == null ? first : second, Map.of());
    final var linked = mine != null && theirs != null;
    if (value == held && !linked) {
      return true;
    }
    // Unbound while checking, so that an occurrence is seen as the variable.
    bindings.remove(variable.name());
    if (linked) {
      bindings.remove(theirs.name());
    }
    if (occurs(variable, value, bindings) || linked && occurs(theirs, value, bindings)) {
      return false;
    }
    bindings.put(variable.name(), value);
    if (linked) {
      bindings.put(theirs.name(), variable);
    }
    return true;
  }

  /**
   * What to bind a variable to so that it equals {@code source}, whose value is {@code value}: the
   * variable that holds the value if it carries features, which can still be added to.
   */
  private static Value cell(
      final Value source, final Value value, final Map<String, Value> bindings) {
    final var variable = features(value) == null ? null : last(source, bindings);
    return variable == null ? value : variable;
  }

  /** The last variable on the chain of bindings from {@code value}, or {@code null}. */
  private static Variable last(final Value value, final Map<String, Value> bindings) {
    Variable last = null;
    var current = value;
    while (current instanceof Variable variable) {
      last = variable;
      current = bindings.get(variable.name());
    }
    return last;
  }

  private static ErrorDetails failure(final String code, final String path, final String message) {
    return ErrorDetails.of(code, path.isEmpty() ? message : "Feature '" + path + "': " + message);
  }

  /**
   * Second pass: the merge of {@code left} and {@code right} (either may be {@code null}) with
   * every bound variable substituted. Assumes {@link #bind} succeeded for the pair, so wherever
   * both sides are present they are compatible. With {@code right == null} this is plain
   * substitution. A structure or pair of structures is built once however often it occurs, so
   * structures that share parts keep sharing them.
   */
  private static Value build(
      final Value left, final Value right, final Map<String, Value> bindings) {
    final var root = open(left, right, bindings);
    if (!(root instanceof Frame first)) {
      return (Value) root;
    }
    final var stack = new ArrayDeque<Frame>();
    stack.push(first);
    final var known = new HashMap<Parts, Structure>();
    Value finished = null;
    while (true) {
      final var frame = stack.peek();
      if (finished != null) {
        frame.put(frame.keys.get(frame.index - 1), finished);
        finished = null;
      }
      if (frame.index == frame.keys.size()) {
        stack.pop();
        final var structure = frame.finish();
        known.put(frame.parts, structure);
        finished = frame.wrap(structure);
        if (stack.isEmpty()) {
          return finished;
        }
        continue;
      }
      final var key = frame.keys.get(frame.index++);
      final var next =
          open(
              frame.parts.left().get(key),
              frame.parts.right() == null ? null : frame.parts.right().get(key),
              bindings);
      if (next instanceof Frame child) {
        final var built = known.get(child.parts);
        if (built != null) {
          frame.put(key, child.wrap(built));
        } else {
          stack.push(child);
        }
      } else {
        frame.put(key, (Value) next);
      }
    }
  }

  /** Either the finished value for a pair, or a {@link Frame} when it is a structure to build. */
  private static Object open(
      final Value left, final Value right, final Map<String, Value> bindings) {
    final var a = left == null ? null : deref(left, bindings);
    final var b = right == null ? null : deref(right, bindings);
    if (a == null || b == null || a == b) {
      final var single = a == null ? b : a;
      if (Values.ground(single)) {
        return single;
      }
      final var structure = features(single);
      return structure == null ? single : new Frame(single, structure, null, text(single));
    }
    final var fa = features(a);
    final var fb = features(b);
    if (fa != null && fb != null) {
      // Text stays only where both have the same, so the order of merging does not matter (S-F5).
      return new Frame(a, fa, fb, text(a) != null && text(a).equals(text(b)) ? text(a) : null);
    }
    // Anything else is already equal, except a variable while merging, which stands for both.
    return b instanceof Variable ? b : a;
  }

  /** The text of a constituent binding, or {@code null} for other values. */
  private static String text(final Value value) {
    return value instanceof Binding binding ? binding.text() : null;
  }

  /** {@code structure}, as a constituent binding if {@code text} is not null. */
  private static Value carry(final String text, final Structure structure) {
    return text == null ? structure : new Binding(text, structure);
  }

  /**
   * The feature structure of a structure or a constituent binding, or {@code null} for other
   * values.
   */
  private static Structure features(final Value value) {
    return switch (value) {
      case Structure structure -> structure;
      case Binding binding -> binding.features();
      default -> null;
    };
  }

  private static Value deref(final Value value, final Map<String, Value> bindings) {
    var current = value;
    while (current instanceof Variable(String name) && bindings.get(name) != null) {
      current = bindings.get(name);
    }
    return current;
  }

  /**
   * Occurs check: true if {@code variable} appears in {@code value}, including inside bindings
   * (S-F2).
   */
  private static boolean occurs(
      final Variable variable, final Value value, final Map<String, Value> bindings) {
    final var visited = Collections.newSetFromMap(new IdentityHashMap<Structure, Boolean>());
    final var stack = new ArrayDeque<Value>();
    stack.push(value);
    while (!stack.isEmpty()) {
      final var current = deref(stack.pop(), bindings);
      if (current instanceof Variable(String name)) {
        if (name.equals(variable.name())) {
          return true;
        }
        continue;
      }
      final var structure = features(current);
      if (structure != null && !structure.ground() && visited.add(structure)) {
        for (final var key : structure.keys()) {
          stack.push(structure.get(key));
        }
      }
    }
    return false;
  }

  /** A pair of values still to be unified, and the feature path that led to it (for messages). */
  private record Pair(Value left, Value right, String path) {}

  /** Two structures, compared by identity; {@code right} is null for one structure alone. */
  record Parts(Structure left, Structure right) {
    @Override
    public boolean equals(final Object object) {
      return object instanceof Parts other && left == other.left && right == other.right;
    }

    @Override
    public int hashCode() {
      return 31 * System.identityHashCode(left) + System.identityHashCode(right);
    }
  }

  /** A structure under construction in the second pass. */
  private static final class Frame {
    private final Value source;
    private final Parts parts;
    private final String text;
    private final List<String> keys;
    private final Structure.Builder builder = Structure.builder();
    private int index;
    private boolean changed;

    /**
     * @param source the value that {@code left} are the features of
     * @param left the structure to substitute, or to merge with {@code right}
     * @param right the other structure, or null
     * @param text the text the result carries, or null
     */
    private Frame(
        final Value source, final Structure left, final Structure right, final String text) {
      this.source = source;
      this.parts = new Parts(left, right);
      this.text = text;
      final var union = new LinkedHashSet<>(left.keys());
      if (right != null) {
        union.addAll(right.keys());
      }
      this.keys = new ArrayList<>(union);
    }

    private void put(final String key, final Value value) {
      changed |= value != parts.left().get(key);
      builder.with(key, value);
    }

    /** The structure built, or the left one itself if nothing in it changed. */
    private Structure finish() {
      return changed ? builder.build() : parts.left();
    }

    /** {@code structure} with this frame's text, or {@link #source} itself if that is the same. */
    private Value wrap(final Structure structure) {
      return structure == parts.left() && Objects.equals(text, text(source))
          ? source
          : carry(text, structure);
    }
  }
}
