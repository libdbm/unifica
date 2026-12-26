package com.libdbm.ugf.constraints;

import com.libdbm.ugf.features.Binding;
import com.libdbm.ugf.features.Bindings;
import com.libdbm.ugf.features.BooleanConstant;
import com.libdbm.ugf.features.Structure;
import com.libdbm.ugf.features.Unifier;
import com.libdbm.ugf.features.Value;
import com.libdbm.ugf.features.Variable;
import java.util.HashMap;
import java.util.Map;

/**
 * What the constraints of a production read for one of its labels (S-C11): the features of the
 * constituent unified with those written on its element, under all the bindings of the production.
 * A feature that only the element has is left out while it is a variable that nothing binds.
 *
 * @param value the constituent's text and features, with the element's variables in place
 * @param open the paths of the variables that only the element has, as nested structures
 */
public record Label(Binding value, Structure open) {

  /**
   * Creates a label.
   *
   * @param written the features written on the element
   * @param features the features of the constituent, which unify with {@code written}
   */
  public static Label of(final String text, final Structure written, final Structure features) {
    // The element's variables stay in place, so that later bindings of them are seen.
    return new Label(Binding.of(text, Unifier.join(written, features)), open(written, features));
  }

  /** The value that constraints read, given all the bindings of the production. */
  public Binding resolve(final Bindings bindings) {
    if (open.isEmpty()) {
      return (Binding) Unifier.substitute(value, bindings);
    }
    final var hidden = new HashMap<>(bindings.values());
    final var masked = mask(value, open, bindings, hidden);
    return (Binding) Unifier.substitute(masked, new Bindings(hidden));
  }

  /**
   * {@code value} without the features at the paths in {@code open} that nothing binds. A path can
   * lead through a variable, which the constituent can have elsewhere too, so what the variable
   * holds is masked in {@code hidden}, a copy of {@code bindings}.
   */
  private static Value mask(
      final Value value,
      final Structure open,
      final Bindings bindings,
      final Map<String, Value> hidden) {
    if (value instanceof Variable variable) {
      final var last = last(variable, bindings);
      final var held = hidden.get(last.name());
      if (held != null) {
        hidden.put(last.name(), mask(held, open, bindings, hidden));
      }
      return value;
    }
    if (value instanceof Binding(String text, Structure features)) {
      return Binding.of(text, (Structure) mask(features, open, bindings, hidden));
    }
    if (!(value instanceof Structure structure)) {
      return value;
    }
    final var builder = Structure.builder();
    for (final var key : structure.keys()) {
      final var feature = structure.get(key);
      if (open.get(key) instanceof Structure inner) {
        builder.with(key, mask(feature, inner, bindings, hidden));
      } else if (!(open.has(key)
          && feature instanceof Variable variable
          && bindings.get(last(variable, bindings).name()) == null)) {
        builder.with(key, feature);
      }
    }
    return builder.build();
  }

  /** The variable at the end of the chain of bindings, which holds the value for all of them. */
  private static Variable last(final Variable variable, final Bindings bindings) {
    var last = variable;
    while (bindings.get(last.name()) instanceof Variable next) {
      last = next;
    }
    return last;
  }

  /**
   * The variables written on an element where the constituent has no feature: a structure with the
   * same paths. A variable of the constituent has no features of its own. Recursion is as deep as
   * the features written in the grammar.
   */
  private static Structure open(final Structure written, final Structure features) {
    final var builder = Structure.builder();
    for (final var key : written.keys()) {
      final var own = features.get(key);
      if (written.get(key) instanceof Variable && own == null) {
        builder.with(key, BooleanConstant.of(true));
      } else {
        final var open = open(features(written.get(key)), features(own));
        if (!open.isEmpty()) {
          builder.with(key, open);
        }
      }
    }
    return builder.build();
  }

  /** The features of a structure or a {@link Binding}; none for any other value. */
  private static Structure features(final Value value) {
    return switch (value) {
      case Structure structure -> structure;
      case Binding binding -> binding.features();
      case null, default -> Structure.EMPTY;
    };
  }
}
