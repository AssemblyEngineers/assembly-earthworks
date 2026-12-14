package earthworks.studio;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// Reads design members and preserves source spans for adding a fitted element's name.
record DesignFile(String text, List<Block> blocks) {
  private static final int LINE_LIMIT = 120;
  private static final Pattern WORD = Pattern.compile("[a-z][a-z0-9_]*");

  /// A named block and the member spans within its braces.
  record Block(String kind, String name, Fields body) {}

  /// Only collections need structure; an unrelated scalar is retained exactly as written.
  sealed interface Value permits Atom, Items, Fields {
    /// Returns the items in source order; a non-list value is refused.
    default List<Value> items() {
      if (this instanceof Items list) return list.values();
      throw new IllegalArgumentException("Expected a list in the design file.");
    }

    /// Returns the exact source spelling of a scalar; collection values are refused.
    default String scalar() {
      if (this instanceof Atom atom) return atom.text();
      throw new IllegalArgumentException("Expected a single value in the design file.");
    }

    /// Returns a bare word, such as an element name or a choice; a quoted string is refused.
    default String word() {
      String text = scalar();
      if (!WORD.matcher(text).matches())
        throw new IllegalArgumentException("Expected a bare word in the design file.");
      return text;
    }

    /// Reads a required record member; a missing member or non-record is refused.
    default Value member(String key) {
      if (this instanceof Fields fields && fields.values().containsKey(key))
        return fields.values().get(key);
      throw new IllegalArgumentException("Missing " + key + " in the design file.");
    }
  }

  /// Keeps the spelling of a number, a bare word or a quoted string.
  record Atom(String text) implements Value {}

  /// Retains the bracket offsets and the last item's span for a list insertion. A list with no item
  /// has no span.
  record Items(List<Value> values, int open, int close, int lastStart, int lastEnd)
      implements Value {}

  /// Keeps members in source order and retains the closing brace offset for a member insertion.
  record Fields(Map<String, Value> values, int close) implements Value {}

  /// Reads the source structure without assigning Engine semantics to unrelated blocks or members.
  static DesignFile read(String text) {
    var reader = new Reader(text);
    var blocks = new ArrayList<Block>();
    while (!reader.finished()) {
      if (!blocks.isEmpty()) reader.requireGap();
      String kind = reader.name();
      reader.requireGap();
      reader.withoutComment();
      String name = reader.name();
      reader.withoutComment();
      blocks.add(new Block(kind, name, reader.fields(0)));
    }
    return new DesignFile(text, List.copyOf(blocks));
  }

  /// Reads one unambiguous earthwork in the captured text.
  Optional<Block> earthwork(String name) {
    List<Block> matches =
        blocks.stream()
            .filter(block -> block.kind().equals("earthwork") && block.name().equals(name))
            .toList();
    if (matches.size() > 1)
      throw new IllegalArgumentException("More than one earthwork is named " + name + ".");
    return matches.stream().findFirst();
  }

  /// Links a newly drawn element without changing the surrounding design or duplicating a fit.
  Optional<String> appendFit(String earthwork, String name) {
    return earthwork(earthwork).flatMap(block -> appendFit(block, name));
  }

  /// Keeps an existing name list's comments and wraps inline lists at the canonical limit.
  private Optional<String> appendFit(Block block, String item) {
    String unit = unit();
    String member = "fits";
    Value value = block.body().values().get(member);
    if (value == null) {
      String indent = memberIndent(block);
      int before = indent.length() + member.length() + " = ".length();
      return Optional.of(
          insertMember(block, member, scalarList(List.of(item), indent, before, unit)));
    }
    Items list = listMember(value, member);
    if (list.values().stream().anyMatch(existing -> existing.scalar().equals(item)))
      return Optional.empty();
    String listIndent = indentation(list.open());
    if (list.values().isEmpty()) {
      if (hasLayoutText(list)) return Optional.of(insertAtClose(list, listIndent + unit, item));
      return Optional.of(
          replaceList(list, scalarList(List.of(item), listIndent, before(list), unit)));
    }
    if (ownLine(list.close())) {
      String itemIndent =
          ownLine(list.lastStart()) ? indentation(list.lastStart()) : listIndent + unit;
      return Optional.of(insertAtClose(list, itemIndent, item));
    }
    if (hasLayoutText(list)) return Optional.of(insert(list.lastEnd(), ", " + item));
    var items = new ArrayList<String>();
    for (Value existing : list.values()) items.add(existing.scalar());
    items.add(item);
    return Optional.of(replaceList(list, scalarList(items, listIndent, before(list), unit)));
  }

  /// A long fits list uses one name to a line, matching the design formatter.
  private static String scalarList(List<String> items, String indent, int before, String unit) {
    String oneLine = items.stream().collect(Collectors.joining(", ", "[", "]"));
    if (before + oneLine.codePointCount(0, oneLine.length()) <= LINE_LIMIT) return oneLine;
    String inner = indent + unit;
    return items.stream().map(item -> inner + item).collect(Collectors.joining(",\n", "[\n", "\n"))
        + indent
        + "]";
  }

  private static Items listMember(Value value, String member) {
    if (value instanceof Items list) return list;
    throw new IllegalArgumentException(member + " must be a list.");
  }

  /// Creates a member on its own line before the block's closing brace.
  private String insertMember(Block block, String member, String value) {
    int close = block.body().close();
    String line = memberIndent(block) + member + " = " + value + "\n";
    if (ownLine(close)) return insert(lineStart(close), line);
    // A block written on one line gives up the space before its brace to the new line.
    int start = close;
    while (start > 0 && (text.charAt(start - 1) == ' ' || text.charAt(start - 1) == '\t')) start--;
    String addition = "\n" + line + indentation(close);
    return text.substring(0, start) + lineEnding(addition) + text.substring(close);
  }

  /// Puts an item on its own line before a closing bracket that has its own line, and separates it
  /// from the item above with a comma that stays beside that item, ahead of any comment.
  private String insertAtClose(Items list, String itemIndent, String item) {
    String added = insert(lineStart(list.close()), itemIndent + item + "\n");
    if (list.values().isEmpty()) return added;
    return added.substring(0, list.lastEnd()) + "," + added.substring(list.lastEnd());
  }

  private String replaceList(Items list, String replacement) {
    return text.substring(0, list.open())
        + lineEnding(replacement)
        + text.substring(list.close() + 1);
  }

  /// True when a comment, or text that might be one, sits between the brackets.
  private boolean hasLayoutText(Items list) {
    String inside = text.substring(list.open() + 1, list.close());
    return inside.indexOf('#') >= 0 || list.values().isEmpty() && !inside.isBlank();
  }

  /// The code points on a list's line ahead of its opening bracket.
  private int before(Items list) {
    return text.codePointCount(lineStart(list.open()), list.open());
  }

  private String memberIndent(Block block) {
    return indentation(block.body().close()) + unit();
  }

  /// The file's own step of indentation: its smallest, so a continuation line never sets it. A file
  /// with no indented line gets the two spaces of canonical form.
  String unit() {
    String smallest = null;
    for (String line : text.split("\n", -1)) {
      int end = 0;
      while (end < line.length() && (line.charAt(end) == ' ' || line.charAt(end) == '\t')) end++;
      boolean code = end > 0 && end < line.length() && "#\r".indexOf(line.charAt(end)) < 0;
      if (code && (smallest == null || end < smallest.length())) smallest = line.substring(0, end);
    }
    return smallest == null ? "  " : smallest;
  }

  private int lineStart(int offset) {
    return text.lastIndexOf('\n', offset - 1) + 1;
  }

  private String indentation(int offset) {
    int start = lineStart(offset);
    int end = start;
    while (end < text.length() && (text.charAt(end) == ' ' || text.charAt(end) == '\t')) end++;
    return text.substring(start, end);
  }

  /// True when nothing but indentation comes before the offset on its line.
  private boolean ownLine(int offset) {
    return text.substring(lineStart(offset), offset).isBlank();
  }

  private String insert(int offset, String addition) {
    return text.substring(0, offset) + lineEnding(addition) + text.substring(offset);
  }

  /// An inserted line ends as the file's lines do, so a CRLF file stays CRLF.
  private String lineEnding(String addition) {
    return text.contains("\r\n") ? addition.replace("\n", "\r\n") : addition;
  }

  /// A forward-only token reader. Delimiters in strings and comments are never edit positions.
  private static final class Reader {
    private static final String PRINTABLE =
        "\\x20-\\x7e\\xa0-\\uD7FF\\uE000-\\uFFFD\\x{10000}-\\x{10FFFF}";
    private static final String LAYOUT = "(?:[ \\t\\n]++|\\r\\n|#[\\t" + PRINTABLE + "]*+)*+";
    private static final String STRING = "\"(?:[" + PRINTABLE + "&&[^\"\\\\]]++|\\\\[\"\\\\])*+\"";
    private static final String UNSIGNED = "(?:0|[1-9][0-9]*+)";
    private static final String INTEGER = "(?:0|-?[1-9][0-9]*+)";
    private static final String NUMBER =
        "(?:-0\\.(?=[0-9]*[1-9])[0-9]++|" + INTEGER + "(?:\\.[0-9]++|/" + UNSIGNED + ")?)";
    private static final Pattern TOKEN =
        Pattern.compile(
            LAYOUT + "(" + STRING + "|[a-z][a-z0-9_]*+|" + NUMBER + "|[\\[\\]{}=,]|\\z)");
    private final Matcher tokens;
    private final String source;
    private String token;
    private int consumedEnd;

    Reader(String text) {
      source = text;
      tokens = TOKEN.matcher(text);
      advance();
    }

    /// Keeps preceding layout so grammar checks distinguish required gaps from comments.
    private void advance() {
      if (!tokens.lookingAt())
        throw new IllegalArgumentException(
            "Cannot read the design file near character " + tokens.regionStart() + ".");
      token = tokens.group(1);
    }

    void requireGap() {
      if (tokens.regionStart() == offset())
        throw new IllegalArgumentException("Expected a separator at character " + offset() + ".");
    }

    void withoutComment() {
      for (int i = tokens.regionStart(); i < offset(); i++)
        if (source.charAt(i) == '#')
          throw new IllegalArgumentException("Unexpected comment at character " + i + ".");
    }

    boolean finished() {
      return token.isEmpty();
    }

    int offset() {
      return tokens.start(1);
    }

    /// Consumes the current token and retains layout before the next token for grammar checks.
    private String take() {
      String result = token;
      if (finished()) throw new IllegalArgumentException("Unexpected end of the design file.");
      consumedEnd = tokens.end();
      tokens.region(tokens.end(), tokens.regionEnd());
      advance();
      return result;
    }

    private void expect(String expected) {
      if (!token.equals(expected))
        throw new IllegalArgumentException(
            "Expected " + expected + " at character " + offset() + ".");
      take();
    }

    String name() {
      if (finished() || token.charAt(0) < 'a' || token.charAt(0) > 'z')
        throw new IllegalArgumentException("Expected a design name at character " + offset() + ".");
      return take();
    }

    /// Reads each named member exactly once so an edit cannot choose between duplicates.
    Fields fields(int depth) {
      if (depth > 64) throw new IllegalArgumentException("Design values are nested too deeply.");
      expect("{");
      var values = new LinkedHashMap<String, Value>();
      while (!token.equals("}")) {
        if (!values.isEmpty()) requireGap();
        String key = name();
        withoutComment();
        expect("=");
        withoutComment();
        if (values.putIfAbsent(key, value(depth + 1)) != null)
          throw new IllegalArgumentException("Repeated design member: " + key);
      }
      int close = offset();
      take();
      return new Fields(Collections.unmodifiableMap(values), close);
    }

    /// Reads a nested value, bounding recursion independently of design validity.
    private Value value(int depth) {
      if (depth > 64) throw new IllegalArgumentException("Design values are nested too deeply.");
      return switch (token) {
        case "{" -> fields(depth);
        case "[" -> list(depth);
        case "]", "}", "=", "," ->
            throw new IllegalArgumentException(
                "Expected a design value at character " + offset() + ".");
        default -> atom();
      };
    }

    /// Quoted strings, numbers and bare words are design scalars.
    private Atom atom() {
      if (token.isEmpty()
          || token.charAt(0) != '"'
              && token.charAt(0) != '-'
              && !Character.isDigit(token.charAt(0))
              && !WORD.matcher(token).matches())
        throw new IllegalArgumentException("Expected a value at character " + offset() + ".");
      return new Atom(take());
    }

    /// A nested list contains scalars alone and has no comments between them.
    private Items scalarList() {
      int open = offset();
      expect("[");
      withoutComment();
      var values = new ArrayList<Value>();
      int lastStart = -1;
      int lastEnd = -1;
      if (!token.equals("]")) {
        lastStart = offset();
        values.add(scalar());
        lastEnd = consumedEnd;
        withoutComment();
        while (token.equals(",")) {
          take();
          withoutComment();
          lastStart = offset();
          values.add(scalar());
          lastEnd = consumedEnd;
          withoutComment();
        }
      }
      int close = offset();
      expect("]");
      return new Items(List.copyOf(values), open, close, lastStart, lastEnd);
    }

    private Atom scalar() {
      if (!token.startsWith("\"") && (token.contains("/") || token.contains(".")))
        throw new IllegalArgumentException(
            "Expected a whole number or text at character " + offset() + ".");
      return atom();
    }

    private Value listItem() {
      return token.equals("[") ? scalarList() : scalar();
    }

    /// The insertion offset follows trailing comments, which remain comments after the edit.
    private Items list(int depth) {
      int open = offset();
      expect("[");
      var values = new ArrayList<Value>();
      int lastStart = -1;
      int lastEnd = -1;
      if (!token.equals("]")) {
        boolean records = token.equals("{");
        lastStart = offset();
        values.add(records ? fields(depth + 1) : listItem());
        lastEnd = consumedEnd;
        while (token.equals(",")) {
          take();
          lastStart = offset();
          values.add(records ? fields(depth + 1) : listItem());
          lastEnd = consumedEnd;
        }
      }
      int close = offset();
      expect("]");
      return new Items(List.copyOf(values), open, close, lastStart, lastEnd);
    }
  }
}
