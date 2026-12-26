package com.libdbm.ugf.parser;

import com.libdbm.ugf.features.Structure;
import java.util.ArrayDeque;
import java.util.List;

/**
 * Parse tree node representing the result of a successful parse.
 *
 * <p>{@link #text()} and {@link #display()} handle a tree of any depth. The {@code equals}, {@code
 * hashCode} and {@code toString} of the records are recursive, so on a tree thousands of levels
 * deep they can exhaust the thread stack.
 */
public sealed interface ParseTree {

  /** The offset in the input where this tree starts. */
  int start();

  /** The offset in the input where this tree ends. */
  int end();

  /** Get the text span covered by this tree */
  default String text(final String input) {
    return input.substring(start(), end());
  }

  /** The texts of this tree's leaves, concatenated: a token node's text, or a leaf's own. */
  default String text() {
    final var builder = new StringBuilder();
    final var stack = new ArrayDeque<ParseTree>();
    stack.push(this);
    while (!stack.isEmpty()) {
      switch (stack.pop()) {
        case Leaf leaf -> builder.append(leaf.text());
        case Node node -> node.children().reversed().forEach(stack::push);
      }
    }
    return builder.toString();
  }

  /** Display the parse tree in a human-readable format. */
  default String display() {
    final var builder = new StringBuilder();
    display(builder, 0);
    return builder.toString();
  }

  /** Appends {@link #display()} to {@code builder}, starting {@code indent} levels deep. */
  default void display(final StringBuilder builder, final int indent) {
    record Line(ParseTree tree, int indent) {}
    final var stack = new ArrayDeque<Line>();
    stack.push(new Line(this, indent));
    while (!stack.isEmpty()) {
      final var line = stack.pop();
      builder.repeat("  ", line.indent());
      switch (line.tree()) {
        case Node node -> {
          builder.append(node.symbol());
          if (node.label() != null) {
            builder.append(":").append(node.label());
          }
          if (!node.features().isEmpty()) {
            builder.append(" ").append(node.features().display());
          }
          for (final var child : node.children().reversed()) {
            stack.push(new Line(child, line.indent() + 1));
          }
        }
        case Leaf leaf -> {
          builder.append("'").append(leaf.text()).append("'");
          if (!leaf.features().isEmpty()) {
            builder.append(" ").append(leaf.features().display());
          }
          builder.append(" [").append(leaf.start()).append(",").append(leaf.end()).append("]");
        }
      }
      builder.append("\n");
    }
  }

  /**
   * An interior node. {@code start} and {@code end} are explicit, so an empty constituent reports
   * its real position (PAR-11).
   */
  record Node(
      String symbol, String label, List<ParseTree> children, Structure features, int start, int end)
      implements ParseTree {
    public Node {
      children = List.copyOf(children);
    }

    /** A node whose span is that of its children (0 for a node without children). */
    public Node(
        final String symbol,
        final String label,
        final List<ParseTree> children,
        final Structure features) {
      this(
          symbol,
          label,
          children,
          features,
          children.isEmpty() ? 0 : children.getFirst().start(),
          children.isEmpty() ? 0 : children.getLast().end());
    }

    public Node(final String symbol, final List<ParseTree> children) {
      this(symbol, null, children, Structure.EMPTY);
    }
  }

  /** Terminal node (leaf) with optional features from token. */
  record Leaf(String text, int start, int end, Structure features) implements ParseTree {
    public Leaf(final String text, final int start, final int end) {
      this(text, start, end, Structure.EMPTY);
    }
  }
}
