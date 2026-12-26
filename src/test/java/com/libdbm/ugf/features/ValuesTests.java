package com.libdbm.ugf.features;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.libdbm.ugf.Result;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ValuesTests {

  private static Variable suffixed(final Variable variable) {
    return new Variable(variable.name() + "'1");
  }

  @Test
  void testRenamesNestedVariables() {
    final var value =
        Structure.builder()
            .with("a", new Variable("X"))
            .with("b", Structure.builder().with("c", new Variable("Y")).build())
            .build();

    final var renamed = (Structure) Values.rename(value, ValuesTests::suffixed);

    assertEquals(new Variable("X'1"), renamed.get("a"));
    assertEquals(new Variable("Y'1"), ((Structure) renamed.get("b")).get("c"));
  }

  /** Review: renaming skipped variables inside constituent bindings. */
  @Test
  void testRenamesInsideBindings() {
    final var binding = Binding.of("dog", Structure.builder().with("n", new Variable("N")).build());
    final var value = Structure.builder().with("b", binding).build();

    final var renamed = (Structure) Values.rename(value, ValuesTests::suffixed);

    final var inner = (Binding) renamed.get("b");
    assertEquals("dog", inner.text());
    assertEquals(new Variable("N'1"), inner.features().get("n"));
  }

  @Test
  void testUnchangedValueIsSameInstance() {
    final var value = Structure.builder().with("a", "b").build();

    assertSame(value, Values.rename(value, ValuesTests::suffixed));
  }

  /** Features are visited in sorted order, so first-occurrence numbering is deterministic. */
  @Test
  void testSortedVisitOrder() {
    final var value =
        Structure.builder().with("z", new Variable("A")).with("a", new Variable("B")).build();
    final var order = new ArrayList<String>();

    Values.rename(
        value,
        variable -> {
          order.add(variable.name());
          return variable;
        });

    assertEquals(List.of("B", "A"), order);
  }

  /** Review M1: deep values cannot exhaust the stack. */
  @Test
  void testDeepValue() {
    Value value = new Variable("X");
    for (var depth = 0; depth < 100_000; depth++) {
      value = Structure.builder().with("n", value).build();
    }

    var renamed = Values.rename(value, ValuesTests::suffixed);

    while (renamed instanceof Structure structure) {
      renamed = structure.get("n");
    }
    assertEquals(new Variable("X'1"), renamed);
  }

  /** Components are checked and copied when a value is built, not when it is first read. */
  @Test
  void testComponentsChecked() {
    assertThrows(NullPointerException.class, () -> new Binding(null, Structure.EMPTY));
    assertThrows(NullPointerException.class, () -> new Binding("a", null));
    assertThrows(NullPointerException.class, () -> Structure.EMPTY.with("a", null));
    final var parts = new ArrayList<>(List.of("w", "cat"));
    final var path = new FeaturePath(parts);
    parts.clear();
    assertEquals("w", path.root());
  }

  /** Parts shared before substitution and renaming are shared after them. */
  @Test
  void testSharingKept() {
    final var shared = Structure.EMPTY.with("v", new Variable("x"));
    final var value = Structure.EMPTY.with("l", shared).with("r", shared);

    final var substituted =
        (Structure) Unifier.substitute(value, new Bindings(Map.of("x", new StringConstant("a"))));
    final var renamed = (Structure) Values.rename(value, variable -> new Variable("y"));

    assertSame(substituted.get("l"), substituted.get("r"));
    assertSame(renamed.get("l"), renamed.get("r"));
    assertEquals(Structure.EMPTY.with("v", new StringConstant("a")), substituted.get("l"));
    assertEquals(Structure.EMPTY.with("v", new Variable("y")), renamed.get("l"));
  }

  private static Bindings bind(final Bindings bindings, final Value left, final Value right) {
    return Unifier.unify(left, right, bindings).orElseThrow().bindings();
  }

  /** The result does not depend on whether equal operands are one instance. */
  @Test
  void testUnifyIgnoresIdentity() {
    final var binding = (Value) Binding.of("a", Structure.EMPTY.with("n", new StringConstant("x")));
    final var nested = (Value) Structure.EMPTY.with("b", binding);
    final var copies =
        Map.of(
            binding,
            (Value) Binding.of("a", Structure.EMPTY.with("n", new StringConstant("x"))),
            nested,
            (Value)
                Structure.EMPTY.with(
                    "b", Binding.of("a", Structure.EMPTY.with("n", new StringConstant("x")))));

    final var x = new Variable("x");
    copies.forEach(
        (value, copy) -> {
          assertEquals(value, Unifier.unify(value, copy, Bindings.EMPTY).orElseThrow().value());
          assertEquals(value, Unifier.unify(value, value, Bindings.EMPTY).orElseThrow().value());
          final var bound = Bindings.EMPTY.with("x", value);
          assertEquals(bound, bind(bound, x, value));
          assertEquals(bound, bind(bound, x, copy));
        });
  }

  /** The same holds when substitution brings the binding in. */
  @Test
  void testUnifyIgnoresIdentityOfBound() {
    final var x = new Variable("x");
    final var bound = Bindings.EMPTY.with("x", Binding.of("a"));
    final var value = (Value) Structure.EMPTY.with("f", x);

    assertEquals(
        Unifier.unify(value, Structure.EMPTY.with("f", x), bound).orElseThrow().value(),
        Unifier.unify(value, value, bound).orElseThrow().value());
  }

  /** S-F5: merged bindings keep their text only if they agree on it, in any order. */
  @Test
  void testMergedText() {
    final var one = (Value) Binding.of("a");
    final var other = (Value) Binding.of("b");

    assertEquals(one, Unifier.unify(one, Binding.of("a"), Bindings.EMPTY).orElseThrow().value());
    for (final var value : List.of(other, (Value) Structure.EMPTY)) {
      assertEquals(
          Structure.EMPTY, Unifier.unify(one, value, Bindings.EMPTY).orElseThrow().value());
      assertEquals(
          Structure.EMPTY, Unifier.unify(value, one, Bindings.EMPTY).orElseThrow().value());
    }
  }

  /** What one use of a variable adds is in force for the next, also through an alias. */
  @Test
  void testMergedStructuresKept() {
    final var x = new Variable("x");
    final var y = new Variable("y");
    final var bar = Structure.EMPTY.with("bar", new StringConstant("x"));
    final var foo = Structure.EMPTY.with("foo", new StringConstant("x"));
    final var other = Structure.EMPTY.with("foo", new StringConstant("y"));

    final var bound = bind(bind(bind(Bindings.EMPTY, x, bar), y, x), x, foo);

    assertEquals(bar.with("foo", new StringConstant("x")), Unifier.substitute(y, bound));
    assertInstanceOf(Result.Failure.class, Unifier.unify(y, (Value) other, bound));
  }

  /** S-F3: merging cannot build a structure that contains itself. */
  @Test
  void testCyclicMergeFails() {
    final var x = new Variable("x");
    final var y = new Variable("y");
    final var bound =
        bind(
            bind(Bindings.EMPTY, x, Structure.EMPTY.with("a", new StringConstant("x"))),
            y,
            Structure.EMPTY.with("k", x));

    assertInstanceOf(
        Result.Failure.class, Unifier.unify(x, (Value) Structure.EMPTY.with("k", x), bound));
    assertInstanceOf(Result.Failure.class, Unifier.unify((Value) x, y, bound));
  }

  @Test
  void testDisplayLimit() {
    final var value =
        Structure.EMPTY.with("b", Binding.of("a", Structure.EMPTY.with("n", new Variable("x"))));

    assertEquals(value.display(), Values.display(value, 100));
    assertEquals(value.display().substring(0, 5) + "...", Values.display(value, 5));
  }

  /** A feature path is not a value to unify, in the same instance as in an equal copy. */
  @Test
  void testNestedPath() {
    final var value =
        (Value)
            Structure.EMPTY
                .with("f", new FeaturePath(List.of("x", "y")))
                .with("g", new StringConstant("p"));
    final var copy =
        Structure.EMPTY
            .with("f", new FeaturePath(List.of("x", "y")))
            .with("g", new StringConstant("p"));

    for (final var other : List.of(value, copy)) {
      assertInstanceOf(Result.Failure.class, Unifier.unify(value, other, Bindings.EMPTY));
    }
  }

  @Test
  void testDisplayExactLimit() {
    assertEquals("12...", Values.display(new StringConstant("123456789"), 2));
    for (final var value :
        List.of(
            new StringConstant("123"),
            Structure.EMPTY.with("a", new StringConstant("b")),
            Binding.of("a", Structure.EMPTY.with("n", new StringConstant("c"))))) {
      final var text = value.display();

      assertEquals(text, Values.display(value, text.length()));
      assertEquals(
          text.substring(0, text.length() - 1) + "...", Values.display(value, text.length() - 1));
    }
  }
}
