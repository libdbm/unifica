package com.libdbm.ugf.parser;

import java.util.ArrayDeque;

/**
 * The text of a constituent, built by concatenation. Concatenation shares both parts instead of
 * copying them, so the texts of all prefixes of a constituent take space linear in its length. Two
 * texts are equal when their characters are, however they were built.
 */
final class Text {

  static final Text EMPTY = of("");

  /** The most characters in a text: a string of any characters can be this long. */
  static final int LIMIT = Integer.MAX_VALUE / 2 - 8;

  private static final Text SPACE = of(" ");
  private static final long BASE = 1_000_003;

  private final Text left;
  private final Text right;

  /** The characters of a leaf; null for a concatenation. */
  private final String value;

  private final int length;

  /** A polynomial hash of the characters, and {@link #BASE} to the power of the length. */
  private final long hash;

  private final long power;

  private Text(
      final Text left,
      final Text right,
      final String value,
      final int length,
      final long hash,
      final long power) {
    this.left = left;
    this.right = right;
    this.value = value;
    this.length = length;
    this.hash = hash;
    this.power = power;
  }

  static Text of(final String value) {
    var hash = 0L;
    var power = 1L;
    for (var index = 0; index < value.length(); index++) {
      hash = hash * BASE + value.charAt(index);
      power *= BASE;
    }
    return new Text(null, null, value, value.length(), hash, power);
  }

  /** This text, a space, and {@code other}; null if that is longer than {@link #LIMIT}. */
  Text join(final Text other) {
    if ((long) length + SPACE.length + other.length > LIMIT) {
      return null;
    }
    return then(SPACE).then(other);
  }

  private Text then(final Text other) {
    return new Text(
        this,
        other,
        null,
        length + other.length,
        hash * other.power + other.hash,
        power * other.power);
  }

  /** Replaces the concatenations at the top of {@code stack} by their parts, down to a leaf. */
  private static Text leaf(final ArrayDeque<Text> stack) {
    while (stack.peek().value == null) {
      split(stack);
    }
    return stack.pop();
  }

  private static void split(final ArrayDeque<Text> stack) {
    final var text = stack.pop();
    stack.push(text.right);
    stack.push(text.left);
  }

  @Override
  public boolean equals(final Object object) {
    if (this == object) {
      return true;
    }
    return object instanceof Text other
        && length == other.length
        && hash == other.hash
        && matches(other);
  }

  /** Compares the characters, skipping parts that the two texts share. */
  private boolean matches(final Text other) {
    final var mine = new ArrayDeque<Text>();
    final var theirs = new ArrayDeque<Text>();
    mine.push(this);
    theirs.push(other);
    // How much of the leaf at the top of each stack is already compared.
    var left = 0;
    var right = 0;
    while (!mine.isEmpty() && !theirs.isEmpty()) {
      final var a = mine.peek();
      final var b = theirs.peek();
      if (a == b && left == right) {
        mine.pop();
        theirs.pop();
        left = 0;
        right = 0;
      } else if (a.value == null && (b.value != null || a.length >= b.length)) {
        split(mine);
      } else if (b.value == null) {
        split(theirs);
      } else {
        final var size = Math.min(a.length - left, b.length - right);
        if (!a.value.regionMatches(left, b.value, right, size)) {
          return false;
        }
        left += size;
        right += size;
        if (left == a.length) {
          mine.pop();
          left = 0;
        }
        if (right == b.length) {
          theirs.pop();
          right = 0;
        }
      }
    }
    // The lengths are equal, so only empty leaves can remain.
    return true;
  }

  @Override
  public int hashCode() {
    return Long.hashCode(hash);
  }

  /** The characters as one string. */
  @Override
  public String toString() {
    final var builder = new StringBuilder(length);
    final var stack = new ArrayDeque<Text>();
    stack.push(this);
    while (!stack.isEmpty()) {
      builder.append(leaf(stack).value);
    }
    return builder.toString();
  }
}
