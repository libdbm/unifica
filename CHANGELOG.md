# Changelog

## [3.0.1]

### Fixed

- Building the tree of a long `+` or `*` list takes linear time (S-T2). It was quadratic.

## [3.0.0]

3.0.0 fixes wrong trees and unbounded parses found in a review of 2.1.0, and removes API that nothing used. See
[MIGRATION.md](MIGRATION.md#from-210-to-300) for what to change.

### Fixed

- A constituent on a cycle of unit or empty productions could lose its children, and such a cycle was reported as an
  ambiguity (S-P9, S-P4).
- Skip categories with constraints took time exponential in the number of consecutive matches, ignored the deadline and
  could exhaust the stack (S-T2). They now take linear time.
- Feature structures that share parts were expanded on every completion, which took exponential time and memory.
- `at_position`, `in_state`, `state_depth`, `state_contains` and `at_char_position` resolve variables and feature paths
  in their arguments (S-C11).
- A variable that unifies with several structures keeps what each one adds (S-F5). It kept only the first, so whether a
  conflict was found depended on the order of the elements.
- With alternative caller tokens and no input text, a constraint on a constituent's text considers every alternative
  (S-L6). It saw only one of those with the same span, so valid parses could be rejected. Where the alternatives have
  different texts, the number of states can now grow with every combination of them; see
  [MIGRATION.md](MIGRATION.md#from-210-to-300).
- A constraint on a label reads the features the constituent has under all the bindings of the production (S-C11). It
  read those it had when it was added, so a value supplied by a later element was missing, and the parser could select
  a tree that the constraint rejects.
- Caller edges between the same nodes that start at different offsets are told apart, so a constraint on a text no
  longer applies to the wrong one (S-P9).
- A constituent's text that is too long for a string ends the parse with `LIMIT` and the reason `Stop.TEXT`.
- Selecting a tree among the derivations of a cycle takes bounded work. In a grammar where many symbols derive each
  other, the tree can be another than S-P3 prefers once that work is spent (S-P9).
- Productions keep their declaration order when those of one symbol are not together, in a file or across imports
  (S-I1). They were ordered symbol by symbol, so S-P3 could prefer the wrong tree.
- Comparing equal feature structures that share parts takes time bounded by their distinct parts, and structures nested
  through `Binding` values compare and hash at any depth (S-T2). A caller's tokens could cause either.
- A constraint no longer makes the parser count the tokens before every node unless it calls a positional predicate, and
  the count observes the deadline (S-T2). It takes much less memory, which `Limits.positions` bounds.
- Choosing among the derivations of a long ambiguous list takes linear time. It was quadratic.
- A token graph whose enhancer adds a node past the end of the input is refused. It caused an exception.
- The linter reports a constraint that names an unlabelled nonterminal, which never resolves to anything.
- An import finds `name.ug` when a directory `name` is beside it.
- `\f` in a literal is a form feed. It was the letter `f`.
- `VocabularyGenerator` returns a single punctuation character as it is, as documented.
- Equal groups in different productions no longer share auxiliary productions (S-G5). A repetition inside an equal one
  was taken for a cycle.
- The generator checks a production's constraints without the values that its parent supplies, as the parser does. It
  could miss sentences.
- The generator finds sentences where a constituent uses one variable for several features (S-F5). It took what the
  parent has in one of those places as true of the others.
- An empty constituent that fills two elements of a production has separate variables in each (S-F5).
- Messages and diagnostics cut off long feature values. Printing one that shares parts could exhaust memory (S-T2).
- Unifying two different structures that share parts takes time bounded by their distinct parts. It was exponential.
- `TokenSource` refuses tokens that start before offset 0.
- A production imported by two paths is included once (S-I2). It was duplicated, and every use was ambiguous.
- `is_capitalized` reads a code point, so it works outside the basic multilingual plane.
- `ParseTree.text()` and `display()` work on trees of any depth.
- The linter reports unbound labels in feature paths, and never-holding soft groups inside a conjunction.
- `ImportGraph.toDot()` escapes quotes and backslashes in names.

### Changed

- A circular import is a failure with code `import.cycle` (S-I3). It loaded an incomplete grammar with a warning.
- `Node` rejects a negative id or offset. `Structure` and `Binding` reject null components.
- `*` and `+` take a number of states linear in the length of the list, unless the repeated element can be
  empty, can be the same repetition alone, or shares variables with the rest of the production.
- Trees that agree in productions, spans and tokens, and differ in which element of a production each child fills, are
  chosen by a new rule in S-P3: the element written earlier comes first. The choice depended on processing order.
- Unifying two `Binding` values with the same text gives a `Binding` with that text. The result had no text. A `Binding`
  that unifies with a structure has no text afterwards, also where a constraint reads it through a label.
- `Production` has a `positions` component, `GrammarRule` has a `labels` component, and `Grammar` has a
  `declarations` component. `Limits` has a `positions` component, 256 MB unless set.
- Each node's agenda is processed cheapest first, so weighted grammars create fewer states. The order of observer
  events can differ.
- A fixed `Random` seed generates different sentences than in 2.1.0.
- `matches` looks up compiled patterns without a lock.
- `LoggingObserver.events()` returns `List<ParseEvent>`, and `events(Class)` accepts only event types.

### Added

- `ParseEvent`, a sealed interface that every `ParseEvents` record implements.
- `Token.Builder.category`, `Expression.calls`, `Plan.calls`, `Values.ground`, `Values.display`, `Unifier.join`,
  `Unifier.link`, `GrammarRule.defined`, `Label`, `Predicates.reads`, `Limits.positions`, `Stop.POSITIONS` and
  `Stop.TEXT`.

### Removed

- `Value.isVariable`, and `WRONG_START`, `UNIFICATION` and `DROPPED` of `ParseDiagnostics.FailureKind`, which nothing
  reported.
- `features.Utilities`, `generator.TokenMatchGenerator` and the four-argument `Unifier.unify`.
- The default implementations of `ParseTree.start()` and `end()`, which `Node` and `Leaf` always overrode.

## [2.1.0]

### Added

- `{TOKEN}` takes a feature block, `{TOKEN}{cat: noun, lemma: $L}`, which unifies with the features of the token that
  fills it (S-F5): a conflicting token does not fill it, and variables bind from the token for the rest of the
  production. A `{TOKEN}` inside a group or repetition shares its variables with the enclosing production (S-G4), and
  the linter counts them as bound. Conformance case `feature-token-match`.

### Changed

- `RuleElement.TokenMatch` and `compiler.Element.Token` have a `features` component.

## [2.0.0]

2.0.0 replaces the parsing pipeline and is not source compatible with 1.x. See [MIGRATION.md](MIGRATION.md) for
every removed API and its replacement, and [docs/SEMANTICS.md](docs/SEMANTICS.md) for the normative semantics.

### Changed

- Grammars are compiled once into an immutable `Compiled` form and parsed by an immutable, thread-safe `Parser`, with
  one `Session` per parse.
- Expected failures are returned as `Result<T, ErrorDetails>` values instead of thrown exceptions, across loading,
  compiling, parsing, unification and generation.
- The lexer produces a token graph that keeps every category of the longest match (S-L2), and caller tokens carry an
  explicit category (S-L6).
- `ParseResult` reports an `Outcome` (`ACCEPTED`, `REJECTED`, `LIMIT`, `CANCELLED`), a 64-bit penalty, whether the
  parse was ambiguous, and statistics. Diagnostics are off by default.
- Constraints are `Expression`s evaluated through a `Plan`, and predicates are registered in a `Predicates` registry.
  Unknown predicates and wrong arities are compile errors (S-C8).
- Soft-group weights apply once per group and only on top-level conjuncts (S-C4 to S-C6).
- Ties between equally cheap derivations are broken by production declaration order (S-P3).
- Features reach the parent only through shared variables (S-F5), and numbers compare by value (S-F4).
- `Structure` is immutable.
- `GrammarGenerator` is built with a `Policy`, and every generated sentence is parsed back before it is returned.
- Pattern caches in the `matches` builtin and `Vocabulary.byPattern` compile and filter outside the cache lock, so
  concurrent callers wait only for map operations.

### Added

- `skip` and `whitespace` declarations, top-level `|`, empty alternatives and grouped sequences.
- `@N` production costs (S-P7) and the `==> ^S` transition.
- The `at_end()` and `before(C, ...)` builtins.
- Regex `{n,m}`, lazy and possessive quantifiers, lookbehind, and character classes inside groups.
- `Limits` on states, agenda, packed derivations, graph nodes, depth, tree size, diagnostics and a deadline.
- A conformance corpus (`src/test/resources/conformance`) that checks `docs/SEMANTICS.md`.

### Documentation

- `Predicates.Check` states that a predicate exception propagates out of the parse (S-T1).
- `LoggingObserver` states that it is not thread-safe.
