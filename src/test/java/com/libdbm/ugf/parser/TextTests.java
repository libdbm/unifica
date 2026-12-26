package com.libdbm.ugf.parser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class TextTests {

  private static Text join(final String... words) {
    var text = Text.of(words[0]);
    for (var index = 1; index < words.length; index++) {
      text = text.join(Text.of(words[index]));
    }
    return text;
  }

  @Test
  void testString() {
    assertEquals("a bc d", join("a", "bc", "d").toString());
    assertEquals("a  b", join("a", "", "b").toString());
    assertEquals("", Text.EMPTY.toString());
  }

  /** Equality is by characters, however the text was built. */
  @Test
  void testEquality() {
    final var left = join("a", "bc").join(join("d", "e"));

    for (final var other :
        new Text[] {
          Text.of("a bc d e"), join("a bc", "d e"), Text.of("a").join(join("bc", "d", "e"))
        }) {
      assertEquals(left, other);
      assertEquals(other, left);
      assertEquals(left.hashCode(), other.hashCode());
    }
    assertEquals(join("a", "", "b"), Text.of("a  b"));
    assertNotEquals(left, join("a", "bc", "d", "f"));
    assertNotEquals(left, join("a", "bc", "d"));
  }

  /** A text is never longer than a string can be. */
  @Test
  void testLimit() {
    var text = Text.of("a".repeat(1 << 20));
    for (var level = 0; level < 9; level++) {
      text = text.join(text);
    }

    assertNull(text.join(text));
  }

  /** Comparing texts that are split differently does not copy them. */
  @Test
  void testSplitDifferently() {
    final var count = 32_000;
    final var words = new String[count];
    Arrays.fill(words, "a");
    final var many = join(words);
    final var one = Text.of(String.join(" ", words));
    final var bean = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    final var before = bean.getCurrentThreadAllocatedBytes();

    assertEquals(one, many);
    assertEquals(many, one);
    assertNotEquals(one, Text.of("b").join(many));

    final var used = bean.getCurrentThreadAllocatedBytes() - before;
    assertTrue(used < 40_000_000, "allocated " + used);
  }
}
