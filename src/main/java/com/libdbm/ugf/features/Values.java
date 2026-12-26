package com.libdbm.ugf.features;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.TreeSet;
import java.util.function.UnaryOperator;

/**
 * Traversals over feature values that need no recursion, so deep values cannot exhaust the stack.
 */
public final class Values {

  private Values() {}

  /**
   * {@code value} with every variable replaced by {@code rename}'s result. Structure features are
   * visited in sorted order, so a renaming that numbers variables by first occurrence is
   * deterministic, and constituent bindings are entered through their features. Unchanged parts are
   * returned as the same instances, and a part that occurs more than once is renamed once, so
   * {@code rename} must return equal results for equal variables.
   */
  public static Value rename(final Value value, final UnaryOperator<Variable> rename) {
    if (ground(value)) {
      return value;
    }
    if (!(value instanceof Structure) && !(value instanceof Binding)) {
      return leaf(value, rename);
    }
    final var known = new IdentityHashMap<Value, Value>();
    final var stack = new ArrayDeque<Frame>();
    stack.push(new Frame(value));
    Value finished = null;
    while (true) {
      final var frame = stack.peek();
      if (finished != null) {
        frame.accept(finished);
        finished = null;
      }
      if (frame.done()) {
        stack.pop();
        finished = frame.finish();
        known.put(frame.source, finished);
        if (stack.isEmpty()) {
          return finished;
        }
        continue;
      }
      final var child = frame.next();
      final var renamed = ground(child) ? child : known.get(child);
      if (renamed != null) {
        frame.accept(renamed);
      } else if (child instanceof Structure || child instanceof Binding) {
        stack.push(new Frame(child));
      } else {
        frame.accept(leaf(child, rename));
      }
    }
  }

  /**
   * {@link Value#display()}, cut off after {@code limit} characters. The display of a structure
   * repeats the parts that it shares, so without a limit it can be exponentially longer than the
   * structure is large.
   */
  public static String display(final Value value, final int limit) {
    // Iterative so deeply nested structures cannot overflow the stack (FEA-6).
    final var out = new StringBuilder();
    final var stack = new ArrayDeque<Object>();
    stack.push(value);
    while (!stack.isEmpty() && out.length() <= limit) {
      switch (stack.pop()) {
        case String text -> out.append(text);
        case Structure structure when structure.isEmpty() -> out.append("{}");
        case Structure structure -> {
          final var parts = new ArrayList<Object>();
          for (final var key : structure.keys()) {
            parts.add((parts.isEmpty() ? "{" : ", ") + key + ": ");
            parts.add(structure.get(key));
          }
          parts.add("}");
          parts.reversed().forEach(stack::push);
        }
        case Binding binding when !binding.features().isEmpty() -> {
          stack.push(binding.features());
          stack.push("'" + binding.text() + "'");
        }
        case Value other -> out.append(other.display());
        default -> throw new IllegalStateException("unexpected display part");
      }
    }
    if (out.length() > limit) {
      out.setLength(limit);
      out.append("...");
    }
    return out.toString();
  }

  /** True if no variable or feature path occurs in {@code value}. */
  public static boolean ground(final Value value) {
    return switch (value) {
      case Structure structure -> structure.ground();
      case Binding binding -> binding.features().ground();
      case Variable variable -> false;
      case FeaturePath path -> false;
      case Constant constant -> true;
    };
  }

  private static Value leaf(final Value value, final UnaryOperator<Variable> rename) {
    return value instanceof Variable variable ? rename.apply(variable) : value;
  }

  /** A structure or binding being rebuilt: its children in order and their renamed results. */
  private static final class Frame {
    private final Value source;
    private final List<String> keys;
    private final List<Value> children = new ArrayList<>();
    private final List<Value> results = new ArrayList<>();
    private boolean changed;

    Frame(final Value source) {
      this.source = source;
      switch (source) {
        case Structure structure -> {
          this.keys = List.copyOf(new TreeSet<>(structure.keys()));
          keys.forEach(key -> children.add(structure.get(key)));
        }
        case Binding binding -> {
          this.keys = List.of();
          children.add(binding.features());
        }
        default -> throw new IllegalArgumentException("not a structure or binding: " + source);
      }
    }

    boolean done() {
      return results.size() == children.size();
    }

    Value next() {
      return children.get(results.size());
    }

    void accept(final Value result) {
      changed |= result != children.get(results.size());
      results.add(result);
    }

    Value finish() {
      if (!changed) {
        return source;
      }
      if (source instanceof Binding binding) {
        return Binding.of(binding.text(), (Structure) results.getFirst());
      }
      final var builder = Structure.builder();
      for (var index = 0; index < keys.size(); index++) {
        builder.with(keys.get(index), results.get(index));
      }
      return builder.build();
    }
  }
}
