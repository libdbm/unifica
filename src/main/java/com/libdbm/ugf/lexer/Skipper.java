package com.libdbm.ugf.lexer;

import com.libdbm.ugf.ErrorDetails;
import com.libdbm.ugf.compiler.Compiled;
import com.libdbm.ugf.compiler.Lexeme;
import com.libdbm.ugf.constraints.Environment;
import com.libdbm.ugf.constraints.Evaluator;
import com.libdbm.ugf.constraints.Verdict;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;

/**
 * Discards the text between tokens for one {@link Lexer#tokenize} call (S-L4). Not thread-safe.
 *
 * <p>A skip category whose constraints read whether the input ends after it (S-C7) needs the skip
 * that starts where its match ends. Those are resolved on an explicit stack, and each offset's
 * result is kept, so a long run of such matches takes linear time and cannot exhaust the thread
 * stack.
 */
final class Skipper {

  private final Compiled compiled;
  private final List<Lexeme> lexemes;

  /** Ids of the lexemes whose constraints call a positional predicate. */
  private final Set<Integer> positional;

  /** Whether a skip lexeme can ask for the skip after its match, so that results are kept. */
  private final boolean ahead;

  private final String input;
  private final long deadline;
  private final Map<Lexer.Key, Integer> known = new HashMap<>();
  private ErrorDetails failure;

  Skipper(
      final Compiled compiled,
      final List<Lexeme> lexemes,
      final Set<Integer> positional,
      final String input,
      final long deadline) {
    this.compiled = compiled;
    this.lexemes = lexemes;
    this.positional = positional;
    this.ahead = lexemes.stream().anyMatch(lexeme -> positional.contains(lexeme.id()));
    this.input = input;
    this.deadline = deadline;
  }

  /** Why skipping stopped early, or {@code null}. Offsets are meaningless once this is set. */
  ErrorDetails failure() {
    return failure;
  }

  /** How many results are kept. */
  int kept() {
    return known.size();
  }

  /** The offset after any whitespace and skip-category matches at {@code offset} (S-L4). */
  int skip(final int offset, final List<String> states) {
    final var stack = new ArrayDeque<Scan>();
    stack.push(new Scan(offset));
    while (true) {
      final var scan = stack.peek();
      if (scan.index == 0) {
        failure = Lexer.stopped(deadline);
        if (failure != null) {
          return offset;
        }
      }
      final var next = step(scan, states);
      if (next >= 0) {
        stack.push(new Scan(next));
      } else if (scan.done) {
        stack.pop();
        for (final var start : scan.rounds) {
          known.put(new Lexer.Key(start, states), scan.position);
        }
        if (stack.isEmpty()) {
          return scan.position;
        }
      }
    }
  }

  /**
   * Tries the next pattern of a scan. Returns -1, or the offset whose skip must be resolved before
   * the same pattern can be tried again.
   */
  private int step(final Scan scan, final List<String> states) {
    if (scan.position >= input.length()) {
      scan.done = true;
    } else if (scan.index == 0) {
      if (ahead) {
        final var result = known.get(new Lexer.Key(scan.position, states));
        if (result != null) {
          scan.position = result;
          scan.done = true;
          return -1;
        }
        scan.rounds.add(scan.position);
      }
      scan.round = scan.position;
      if (compiled.whitespace() != null) {
        final var matcher = Lexer.region(compiled.whitespace(), input, scan.position);
        if (matcher.lookingAt()) {
          scan.position = matcher.end();
        }
      }
      scan.index++;
    } else if (scan.index > lexemes.size()) {
      scan.done = scan.position == scan.round;
      scan.index = 0;
    } else {
      final var lexeme = lexemes.get(scan.index - 1);
      final var matcher = Lexer.region(lexeme.pattern(), input, scan.position);
      if ((lexeme.states().isEmpty() || lexeme.states().contains(states.getLast()))
          && matcher.lookingAt()
          && matcher.end() > scan.position) {
        var end = matcher.end() == input.length();
        if (!end && positional.contains(lexeme.id())) {
          // Skip categories apply no transitions, so the states stay the same (S-L4).
          final var result = known.get(new Lexer.Key(matcher.end(), states));
          if (result == null) {
            return matcher.end();
          }
          end = result == input.length();
        }
        if (allowed(lexeme, matcher, states, scan.position, end)) {
          scan.position = matcher.end();
        }
      }
      scan.index++;
    }
    return -1;
  }

  /** True if a skip lexeme's required constraints hold for this match (S-L4). */
  private boolean allowed(
      final Lexeme lexeme,
      final Matcher matcher,
      final List<String> states,
      final int position,
      final boolean end) {
    if (lexeme.plan().isEmpty()) {
      return true;
    }
    final var environment = Environment.of(compiled.predicates()).lexical(states, position);
    final var bound =
        Lexer.bind(environment, lexeme, matcher, input.substring(position, matcher.end()), end);
    return Evaluator.evaluate(lexeme.plan(), bound) instanceof Verdict.Accepted;
  }

  /** One skip in progress. */
  private static final class Scan {
    /**
     * Where each pass over the patterns began, if results are kept: skipping from there gives the
     * same result.
     */
    private final List<Integer> rounds = new ArrayList<>();

    private int position;

    /** Where the current pass began. */
    private int round;

    /** The next pattern: 0 for whitespace, then the skip lexemes from 1. */
    private int index;

    private boolean done;

    Scan(final int position) {
      this.position = position;
    }
  }
}
