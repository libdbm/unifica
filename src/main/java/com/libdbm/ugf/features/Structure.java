package com.libdbm.ugf.features;

import java.util.*;

/**
 * Represents an immutable feature structure - a map from feature names to feature values. Feature
 * structures can be nested, and values can be atomic, variables, or other feature structures.
 *
 * <p>Instances are built with {@link #builder()} or derived with {@link #with(String, Value)};
 * nothing changes a structure after construction, so structures may be shared freely. Because a
 * structure can only contain values that already exist, it cannot contain itself.
 */
public final class Structure implements Value {

  /** The empty structure. */
  public static final Structure EMPTY = new Structure(Map.of());

  private final Map<String, Value> features;
  private final boolean ground;
  private int hash;

  private Structure(final Map<String, Value> features) {
    this.features = Collections.unmodifiableMap(new HashMap<>(features));
    var constant = true;
    for (final var entry : this.features.entrySet()) {
      Objects.requireNonNull(entry.getKey(), "feature name must not be null");
      Objects.requireNonNull(entry.getValue(), "feature value must not be null");
      constant &= Values.ground(entry.getValue());
    }
    this.ground = constant;
  }

  public static Builder builder() {
    return new Builder();
  }

  /** Creates a builder pre-populated with the features of {@code base}. The base is not changed. */
  public static Builder builder(final Structure base) {
    final var builder = new Builder();
    builder.features.putAll(base.features);
    return builder;
  }

  /**
   * Returns a new structure equal to this one with {@code feature} set to {@code value}. This
   * structure is not changed.
   */
  public Structure with(final String feature, final Value value) {
    final var copied = new HashMap<>(features);
    copied.put(feature, value);
    return new Structure(copied);
  }

  /** Gets the value for a feature. */
  public Value get(final String feature) {
    return features.get(feature);
  }

  /** Checks if a feature is present. */
  public boolean has(final String feature) {
    return features.containsKey(feature);
  }

  /** Returns all feature names as an unmodifiable set. */
  public Set<String> keys() {
    return features.keySet();
  }

  /**
   * True if no variable or feature path occurs anywhere in this structure, so substituting or
   * renaming variables cannot change it.
   */
  boolean ground() {
    return ground;
  }

  /** Returns the number of features. */
  public int size() {
    return features.size();
  }

  /** Returns true if this feature structure is empty. */
  public boolean isEmpty() {
    return features.isEmpty();
  }

  @Override
  public boolean isAtomic() {
    return false;
  }

  @Override
  public String display() {
    return Values.display(this, Integer.MAX_VALUE);
  }

  /**
   * Compares by value. Iterative, also through constituent bindings, so deeply nested structures
   * cannot overflow the stack (FEA-6). Two parts that recur together are compared once, so
   * structures that share parts take time polynomial in their distinct parts.
   */
  @Override
  public boolean equals(final Object obj) {
    if (this == obj) return true;
    if (!(obj instanceof Structure other)) return false;
    final var stack = new ArrayDeque<Unifier.Parts>();
    stack.push(new Unifier.Parts(this, other));
    final var entered = new HashSet<Unifier.Parts>();
    while (!stack.isEmpty()) {
      final var pair = stack.pop();
      final var left = pair.left();
      final var right = pair.right();
      if (left == right) {
        continue;
      }
      if (left.features.size() != right.features.size()
          || left.hash != 0 && right.hash != 0 && left.hash != right.hash) {
        return false;
      }
      if (!entered.add(pair)) {
        continue;
      }
      for (final var entry : left.features.entrySet()) {
        final var a = entry.getValue();
        final var b = right.features.get(entry.getKey());
        if (b == null) {
          return false;
        }
        if (a instanceof Structure sa && b instanceof Structure sb) {
          stack.push(new Unifier.Parts(sa, sb));
        } else if (a instanceof Binding ba && b instanceof Binding bb) {
          if (!ba.text().equals(bb.text())) {
            return false;
          }
          stack.push(new Unifier.Parts(ba.features(), bb.features()));
        } else if (!a.equals(b)) {
          return false;
        }
      }
    }
    return true;
  }

  /**
   * Computed once, bottom-up, without recursion (FEA-6). Zero means "not yet computed", so a
   * computed hash is never zero.
   *
   * <p>The cache is safe to share between threads without synchronization, as for {@link
   * String#hashCode()}: an {@code int} is written atomically, the features are final, and every
   * thread computes the same value, so a thread that reads the cache sees either zero, and computes
   * the hash itself, or the correct hash.
   */
  @Override
  public int hashCode() {
    if (hash == 0) {
      final var stack = new ArrayDeque<Structure>();
      stack.push(this);
      while (!stack.isEmpty()) {
        final var top = stack.peek();
        if (top.hash != 0) {
          stack.pop();
          continue;
        }
        var ready = true;
        for (final var value : top.features.values()) {
          final var child = value instanceof Binding binding ? binding.features() : value;
          if (child instanceof Structure structure && structure.hash == 0) {
            stack.push(structure);
            ready = false;
          }
        }
        if (ready) {
          stack.pop();
          var computed = 31;
          for (final var entry : top.features.entrySet()) {
            computed += entry.getKey().hashCode() ^ entry.getValue().hashCode();
          }
          top.hash = computed == 0 ? 1 : computed;
        }
      }
    }
    return hash;
  }

  @Override
  public String toString() {
    return display();
  }

  /** Builder for creating feature structures fluently. */
  public static class Builder {
    private final Map<String, Value> features = new HashMap<>();

    public Builder with(final String feature, final String value) {
      features.put(feature, new StringConstant(value));
      return this;
    }

    public Builder with(final String feature, final long value) {
      features.put(feature, NumericConstant.of(value));
      return this;
    }

    public Builder with(final String feature, final Variable variable) {
      features.put(feature, variable);
      return this;
    }

    public Builder with(final String feature, final Structure nested) {
      features.put(feature, nested);
      return this;
    }

    public Builder with(final String feature, final Value value) {
      features.put(feature, value);
      return this;
    }

    public Structure build() {
      return new Structure(features);
    }
  }
}
