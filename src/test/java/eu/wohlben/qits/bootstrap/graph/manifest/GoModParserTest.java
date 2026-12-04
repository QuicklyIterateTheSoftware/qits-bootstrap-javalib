package eu.wohlben.qits.bootstrap.graph.manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import eu.wohlben.qits.bootstrap.graph.Ecosystem;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** require blocks, single requires, indirect, and the two kinds of replace. */
class GoModParserTest {

  private static ParsedPin find(List<ParsedPin> pins, String name) {
    return pins.stream()
        .filter(pin -> pin.name().equals(name))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no pin " + name + " in " + pins));
  }

  /** The real access-client go.mod: two require blocks, the second all indirect. */
  @Test
  void readsTheRealAccessClient() {
    String goMod = Estate.file("qits-network-access-service", "access-client/go.mod");

    List<ParsedPin> pins = GoModParser.parse("access-client/go.mod", goMod);

    assertEquals(8, pins.size());
    assertEquals(Optional.of("qits.wohlben.eu/access-client"), GoModParser.module(goMod));
    ParsedPin direct = find(pins, "golang.zx2c4.com/wireguard");
    assertEquals(Ecosystem.GO, direct.ecosystem());
    assertEquals("access-client/go.mod", direct.manifestPath());
    assertEquals("v0.0.0-20250521234502-f333402bd9cb", direct.version());
    assertEquals(GoModParser.REQUIRE, direct.location());
    assertTrue(direct.plausible());
    assertFalse(direct.reactorOwn());
    assertEquals(GoModParser.INDIRECT, find(pins, "github.com/google/btree").location());
    assertEquals(
        4, pins.stream().filter(pin -> pin.location().equals(GoModParser.INDIRECT)).count());
  }

  /** The real edge-init go.mod: one single-line require. */
  @Test
  void readsTheRealEdgeInit() {
    String goMod = Estate.file("qits-edge-service", "docker/edge-init/go.mod");

    List<ParsedPin> pins = GoModParser.parse("docker/edge-init/go.mod", goMod);

    assertEquals(1, pins.size());
    assertEquals("golang.org/x/sys", pins.get(0).name());
    assertEquals("v0.32.0", pins.get(0).version());
    assertEquals(GoModParser.REQUIRE, pins.get(0).location());
    assertEquals(Optional.of("qits.wohlben.eu/edge-init"), GoModParser.module(goMod));
  }

  /** replace => ./path: built from this repository, so its own, with the version as required. */
  @Test
  void aLocalReplaceIsTheRepositorysOwn() {
    String goMod =
        """
        module qits.example/app

        require qits.example/lib v0.0.0-00010101000000-000000000000

        replace qits.example/lib => ../lib
        """;

    ParsedPin pin = GoModParser.parse("app/go.mod", goMod).get(0);

    assertEquals("qits.example/lib", pin.name());
    assertTrue(pin.reactorOwn());
    assertEquals(GoModParser.REQUIRE, pin.location());
  }

  /** replace X => Y vN: the build fetches Y at vN, so that is the pin. */
  @Test
  void aVersionedReplaceChangesThePin() {
    String goMod =
        """
        module m
        require (
        \tgolang.org/x/net v0.39.0
        \tgolang.org/x/sys v0.32.0 // indirect
        )
        replace (
        \tgolang.org/x/net => github.com/fork/net v0.40.1
        \tgolang.org/x/sys v0.1.0 => golang.org/x/sys v0.2.0
        )
        """;

    List<ParsedPin> pins = GoModParser.parse("go.mod", goMod);

    assertEquals(2, pins.size());
    ParsedPin moved = pins.get(0);
    assertEquals("github.com/fork/net", moved.name());
    assertEquals("v0.40.1", moved.version());
    assertEquals(GoModParser.REPLACE, moved.location());
    assertFalse(moved.reactorOwn());
    // A replace that names a version applies only to that version.
    assertEquals("golang.org/x/sys", pins.get(1).name());
    assertEquals("v0.32.0", pins.get(1).version());
    assertEquals(GoModParser.INDIRECT, pins.get(1).location());
  }

  /** Quotes, comments and directives that are not pins. */
  @Test
  void skipsWhatIsNotAPin() {
    String goMod =
        """
        // a header comment
        module "qits.example/quoted" // Deprecated: use another
        go 1.25
        toolchain go1.25.1
        exclude a.b/c v1.0.0
        retract (
        \tv1.0.0 // broken
        )
        tool golang.org/x/tools/cmd/stringer
        require "a.b/c" v1.2.3 // a remark, not indirect
        replace d.e/f => ./f
        this is not a directive at all
        """;

    List<ParsedPin> pins = GoModParser.parse("go.mod", goMod);

    assertEquals(1, pins.size());
    assertEquals("a.b/c", pins.get(0).name());
    assertEquals(GoModParser.REQUIRE, pins.get(0).location());
    assertEquals(Optional.of("qits.example/quoted"), GoModParser.module(goMod));
  }

  /** Nothing to read is no pins, never a failure. */
  @Test
  void emptyAndNullYieldNothing() {
    assertTrue(GoModParser.parse("go.mod", "").isEmpty());
    assertTrue(GoModParser.parse("go.mod", null).isEmpty());
    assertEquals(Optional.empty(), GoModParser.module("go 1.25\n"));
  }
}
