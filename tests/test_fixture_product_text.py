"""Keep the component's messages independent of extensions it does not require."""

import json
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
MAIN = [ROOT / project / "src/main" for project in ("authoring", "engine", "studio")]

# Match comments and character literals first so their quotes cannot start a string.
COMMENT = r'//[^\n]*|/\*(?:[^*]|\*(?!/))*\*/'
JAVA = re.compile(
    COMMENT + "|"
    r"""'(?:\\.|[^'\\])*'|"""
    r'(?P<text>"""(?:\\.|(?!""").)*"""|"(?:\\.|[^"\\])*")',
    re.DOTALL,
)
JOIN = re.compile(rf'(?:\s|{COMMENT})*\+(?:\s|{COMMENT})*', re.DOTALL)
KINDS = (
    "road", "street", "bridge", "tunnel", "viaduct", "culvert", "conduit",
    "retaining wall", "lock", "rail",
)
EXTENSIONS = {
    "roadways": r"roadways?",
    "urban_infrastructure": r"urban[\s_-]*infrastructures?",
}


def forbidden_words(requires):
    words = [kind.replace(" ", r"[\s_-]+") + "s?" for kind in KINDS]
    words.extend(pattern for name, pattern in EXTENSIONS.items() if name not in requires)
    return re.compile(r"\b(?:" + "|".join(words) + r")\b", re.IGNORECASE)


def java_texts(source):
    """Group adjacent literals, keeping the source offset of each fragment."""
    parts = []
    end = 0
    for token in JAVA.finditer(source):
        literal = token["text"]
        if literal is None:
            continue
        if parts and not JOIN.fullmatch(source[end:token.start()]):
            yield parts
            parts = []
        quotes = 3 if literal.startswith('"""') else 1
        parts.append((token.start() + quotes, literal[quotes:-quotes]))
        end = token.end()
    if parts:
        yield parts


def source_offset(parts, index):
    """Locate the first character of a match in the original source."""
    for offset, fragment in parts:
        if index < len(fragment):
            return offset + index
        index -= len(fragment)
    raise ValueError("Match outside the text")


def product_texts():
    yield ROOT / "component.json"
    for main in MAIN:
        yield from sorted(main.rglob("*.java"))
        for resource in sorted((main / "resources").rglob("*")):
            if resource.is_file():
                yield resource


def violations(path, source, forbidden):
    texts = java_texts(source) if path.suffix == ".java" else [[(0, source)]]
    for parts in texts:
        text = "".join(fragment for _, fragment in parts)
        for match in forbidden.finditer(text):
            start = source_offset(parts, match.start())
            line = source.count("\n", 0, start) + 1
            yield line, source.splitlines()[line - 1].strip(), match.group()


# These exact entries are vanilla block IDs, not kinds of fitted structure.
# The first conduit holds block data. The other two IDs can be waterlogged.
VANILLA_IDS = {
    ("cherry_wall_sign chest chiseled_bookshelf command_block comparator conduit creeper_head", "conduit"),
    ("cobblestone_wall conduit crimson_fence crimson_hanging_sign crimson_sign crimson_slab", "conduit"),
    ("purple_stained_glass_pane purpur_slab purpur_stairs quartz_slab quartz_stairs rail", "rail"),
}


class ProductTextTest(unittest.TestCase):
    def test_product_texts_only_name_supported_structures(self):
        requires = json.loads((ROOT / "component.json").read_text(encoding="utf-8"))["requires"]
        forbidden = forbidden_words(requires)
        errors = []
        for path in product_texts():
            relative = path.relative_to(ROOT)
            source = path.read_text(encoding="utf-8")
            for line, text, word in violations(path, source, forbidden):
                if relative.as_posix() == "authoring/src/main/java/earthworks/authoring/VanillaTraits.java":
                    if (text, word) in VANILLA_IDS:
                        continue
                errors.append(f"{relative}:{line}: {word!r} in {text}")
        self.assertFalse(errors, "\n" + "\n".join(errors))

    def test_comments_and_substrings_are_ignored_but_text_blocks_are_read(self):
        source = '''/// "road"
        /* "bridge" */ // "lock"
        char quote = '"';
        String label = "broad blocks activator_rail \\"Rail\\"";
        String help = """
            RETAINING WALLS
            """;
        '''
        matches = violations(Path("Help.java"), source, forbidden_words([]))
        self.assertEqual([(line, word) for line, _, word in matches],
                         [(4, "Rail"), (6, "RETAINING WALLS")])

    def test_joined_literals_report_the_line_where_each_match_starts(self):
        source = '''String help = "Use Urban "
            + "Infrastructure";
        String label = "a retaining " // "road"
            + /* "bridge" */ "wall";
        String other = "Use " +
            "BRI" + "DGES";
        String separate = "Urban " + name + "Infrastructure";
        String separateWithComments = "Urban " /* one */ + name /* two */ + "Infrastructure";
        String broad = "b" + "road";
        '''
        matches = violations(Path("Help.java"), source, forbidden_words([]))
        self.assertEqual(list(matches), [
            (1, 'String help = "Use Urban "', "Urban Infrastructure"),
            (3, 'String label = "a retaining " // "road"', "retaining wall"),
            (6, '"BRI" + "DGES";', "BRIDGES"),
        ])

    def test_names_and_kinds_in_resources(self):
        forbidden = forbidden_words([])
        plurals = tuple(kind + "s" for kind in KINDS)
        for word in (*KINDS, *plurals, "Roadways", "Urban Infrastructure", "urban_infrastructure"):
            with self.subTest(word=word):
                matches = violations(Path("help.json"), f'{{"help": "{word.upper()}"}}', forbidden)
                self.assertEqual([match[2] for match in matches], [word.upper()])
        self.assertIsNone(forbidden_words(["roadways"]).search("Roadways"))
        self.assertIsNotNone(forbidden_words(["roadways"]).search("roads"))
