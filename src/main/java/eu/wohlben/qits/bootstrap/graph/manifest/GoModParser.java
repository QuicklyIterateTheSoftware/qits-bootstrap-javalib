package eu.wohlben.qits.bootstrap.graph.manifest;

import eu.wohlben.qits.bootstrap.graph.Ecosystem;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Reads the pins of one {@code go.mod}.
 *
 * <p><b>A go.mod is its own lock.</b> Go's minimal version selection builds with exactly the
 * versions the {@code require} lines name, so a require version is the installed one and needs no
 * second file. {@code go.sum} holds checksums, not choices, and is not read.
 *
 * <p><b>What is read:</b> the {@code module} line, {@code require} lines (in a block or on their own
 * line) and {@code replace} lines. {@code go}, {@code toolchain}, {@code exclude}, {@code retract},
 * {@code tool} and {@code godebug} are skipped: none of them pins a module this platform can bump.
 *
 * <p><b>Locations.</b> A direct require is {@link #REQUIRE}, one marked {@code // indirect} is
 * {@link #INDIRECT} — the only place that flag can go, since {@link ParsedPin} has no field for it —
 * and a require a {@code replace} moved to another version is {@link #REPLACE}, because that is the
 * line that holds the version now.
 *
 * <p><b>Replace, two kinds.</b> {@code replace X => ./path} (or {@code ../path}, or an absolute path)
 * builds X from this repository's own tree: no registry holds the version, so the pin is marked
 * {@link ParsedPin#reactorOwn() reactorOwn}, the same flag a maven reactor module gets. {@code
 * replace X => Y vN} changes the pin: the build fetches Y at vN, so the pin is named Y at vN. A
 * replace with a version on its left ({@code replace X v1 => ...}) applies only when X is required
 * at exactly v1, which is Go's own rule. A replace of a module no require names pins nothing.
 *
 * <p><b>Nothing here throws.</b> A line that will not parse is skipped and what parsed is returned,
 * like {@link GitmodulesParser}: the Go tool is the authority on whether the file is valid.
 */
public final class GoModParser {

  /** The file name, at any depth. */
  public static final String FILE = "go.mod";

  /** The location of a direct require. */
  public static final String REQUIRE = "require";

  /** The location of a require marked {@code // indirect}. */
  public static final String INDIRECT = "require:indirect";

  /** The location of a require a versioned {@code replace} moved. */
  public static final String REPLACE = "replace";

  private GoModParser() {}

  /** The module path the {@code module} line declares, or empty when there is none. */
  public static Optional<String> module(String goMod) {
    for (Line line : lines(goMod)) {
      if (line.verb().equals("module") && line.words().size() == 1) {
        return Optional.of(line.words().get(0));
      }
    }
    return Optional.empty();
  }

  /**
   * The pins of one go.mod.
   *
   * @param manifestPath the file's repository-relative path
   * @param goMod its content
   */
  public static List<ParsedPin> parse(String manifestPath, String goMod) {
    List<Require> requires = new ArrayList<>();
    List<Replace> replaces = new ArrayList<>();
    for (Line line : lines(goMod)) {
      List<String> words = line.words();
      switch (line.verb()) {
        case "require" -> {
          if (words.size() == 2) {
            requires.add(new Require(words.get(0), words.get(1), line.indirect()));
          }
        }
        case "replace" -> replace(words).ifPresent(replaces::add);
        default -> {
          // not a pin
        }
      }
    }
    List<ParsedPin> pins = new ArrayList<>();
    for (Require require : requires) {
      Replace replace = applicable(replaces, require);
      String location = require.indirect() ? INDIRECT : REQUIRE;
      if (replace == null) {
        pins.add(ParsedPin.of(Ecosystem.GO, manifestPath, require.name(), require.version(), null, location));
      } else if (replace.local()) {
        pins.add(
            new ParsedPin(
                Ecosystem.GO, manifestPath, require.name(), require.version(), null, location, true));
      } else {
        pins.add(
            ParsedPin.of(Ecosystem.GO, manifestPath, replace.to(), replace.toVersion(), null, REPLACE));
      }
    }
    return List.copyOf(pins);
  }

  /** The last replace that matches, as Go itself takes the last one written. */
  private static Replace applicable(List<Replace> replaces, Require require) {
    Replace found = null;
    for (Replace replace : replaces) {
      if (replace.from().equals(require.name())
          && (replace.fromVersion() == null || replace.fromVersion().equals(require.version()))) {
        found = replace;
      }
    }
    return found;
  }

  /** {@code X [v] => Y [v]}; a path on the right has no version, a module on the right has one. */
  private static Optional<Replace> replace(List<String> words) {
    int arrow = words.indexOf("=>");
    if (arrow < 1 || arrow > 2) {
      return Optional.empty();
    }
    String from = words.get(0);
    String fromVersion = arrow == 2 ? words.get(1) : null;
    List<String> right = words.subList(arrow + 1, words.size());
    if (right.size() == 1 && isPath(right.get(0))) {
      return Optional.of(new Replace(from, fromVersion, right.get(0), null, true));
    }
    if (right.size() == 2) {
      return Optional.of(new Replace(from, fromVersion, right.get(0), right.get(1), false));
    }
    return Optional.empty();
  }

  /** Go's own rule: a replacement is a directory when it starts like one. */
  private static boolean isPath(String target) {
    return target.startsWith("./")
        || target.startsWith("../")
        || target.equals(".")
        || target.equals("..")
        || target.startsWith("/")
        || target.matches("[A-Za-z]:[\\\\/].*");
  }

  /**
   * Every directive line, with any block opener resolved: a line inside {@code require (...)} is
   * returned with the verb {@code require}, like a single-line require.
   */
  private static List<Line> lines(String goMod) {
    List<Line> lines = new ArrayList<>();
    if (goMod == null) {
      return lines;
    }
    String block = null;
    for (String raw : goMod.split("\r?\n", -1)) {
      String comment = "";
      String code = raw;
      int slashes = commentStart(raw);
      if (slashes >= 0) {
        comment = raw.substring(slashes + 2).trim();
        code = raw.substring(0, slashes);
      }
      List<String> words = words(code);
      if (words.isEmpty()) {
        continue;
      }
      boolean indirect = comment.equals("indirect") || comment.startsWith("indirect;");
      if (block != null) {
        if (words.size() == 1 && words.get(0).equals(")")) {
          block = null;
        } else {
          lines.add(new Line(block, words, indirect));
        }
        continue;
      }
      if (words.size() == 2 && words.get(1).equals("(")) {
        block = words.get(0);
        continue;
      }
      lines.add(new Line(words.get(0), words.subList(1, words.size()), indirect));
    }
    return lines;
  }

  /** Where a {@code //} comment starts, outside a quoted string; -1 when there is none. */
  private static int commentStart(String line) {
    char quote = 0;
    for (int i = 0; i < line.length(); i++) {
      char c = line.charAt(i);
      if (quote != 0) {
        if (c == '\\' && quote == '"') {
          i++;
        } else if (c == quote) {
          quote = 0;
        }
      } else if (c == '"' || c == '`') {
        quote = c;
      } else if (c == '/' && i + 1 < line.length() && line.charAt(i + 1) == '/') {
        return i;
      }
    }
    return -1;
  }

  /** Whitespace-separated words, with Go's quotes taken off; {@code =>} and parens are words. */
  private static List<String> words(String code) {
    List<String> words = new ArrayList<>();
    StringBuilder word = new StringBuilder();
    char quote = 0;
    for (int i = 0; i < code.length(); i++) {
      char c = code.charAt(i);
      if (quote != 0) {
        if (c == '\\' && quote == '"' && i + 1 < code.length()) {
          word.append(code.charAt(++i));
        } else if (c == quote) {
          quote = 0;
        } else {
          word.append(c);
        }
      } else if (c == '"' || c == '`') {
        quote = c;
      } else if (Character.isWhitespace(c)) {
        flush(word, words);
      } else if (c == '(' || c == ')') {
        flush(word, words);
        words.add(String.valueOf(c));
      } else {
        word.append(c);
      }
    }
    flush(word, words);
    return words;
  }

  private static void flush(StringBuilder word, List<String> words) {
    if (!word.isEmpty()) {
      words.add(word.toString());
      word.setLength(0);
    }
  }

  private record Line(String verb, List<String> words, boolean indirect) {}

  private record Require(String name, String version, boolean indirect) {}

  private record Replace(
      String from, String fromVersion, String to, String toVersion, boolean local) {}
}
