"""Where a fixture world keeps its files, and how `ae` is told which assembly it means.

A world holds its declaration and lock at the top, each assembly in a folder of its own, and
everything `ae` records under `.ae-world`. Design files and data keep their paths, relative to
their assembly. The fixtures' worlds have one assembly. Their functions call the world root
`site`, as receipts and servers files do.
"""

import json
import os

# Every script that starts `ae` imports this module. Without the setting, each run would write into
# the log of whoever runs the checks and push that person's own runs out of it.
os.environ["AE_LOG"] = "off"

ASSEMBLY = "bay"
LOCK = "world.lock"
# The commands that work on one assembly. `ae` does not take the only one for granted.
SELECTING = ("plan", "solve")


def assembly(root):
    """The folder that design files and `data` are relative to."""
    return root / ASSEMBLY


def state(root):
    """Plans, captures, registries, jobs, receipts and ownership."""
    return root / ".ae-world"


def full(name):
    """An element's name in plans, results and findings."""
    return f"{ASSEMBLY}.{name}"


def local(element):
    """The name that an element's own files go by, from the name that `ae` gives it."""
    return element.removeprefix(f"{ASSEMBLY}.")


def command(args):
    if args and args[0] in SELECTING and "--assembly" not in args:
        return (args[0], "--assembly", ASSEMBLY, *args[1:])
    return tuple(args)


def declaration_files(root):
    return root / "world.ae", assembly(root) / "assembly.ae"


def declaration(root):
    """The bytes that say which world this is."""
    return b"".join(path.read_bytes() for path in declaration_files(root))


def declare(root, name, uses):
    """Write the world's own file again, for another set of components."""
    (root / "world.ae").write_text(
        f"world {name} {{\n"
        "  format = 2\n"
        "  language = 1\n"
        f"  uses = {json.dumps(uses)}\n"
        "}\n"
    )


def create(root, name, uses, bounds, dimension="minecraft:overworld"):
    """Start an empty world with one assembly. `bounds` is the box as `ae` writes it."""
    state(root).mkdir(parents=True, exist_ok=True)
    # `ae` opens a folder as a world only with exactly these bytes here.
    (state(root) / "format.json").write_text(
        json.dumps({"features": [], "format": 2, "world": name}, separators=(",", ":"))
    )
    declare(root, name, uses)
    # A test may have written its design before the world stood around it.
    assembly(root).mkdir(exist_ok=True)
    (assembly(root) / "assembly.ae").write_text(
        f"assembly {ASSEMBLY} {{\n"
        f'  dimension = "{dimension}"\n'
        f"  bounds = {bounds}\n"
        "}\n"
    )


def records(root):
    """The receipts and ownership that a sandbox gate carries into its next world."""
    return {"ownership": state(root) / "ownership", "receipts": state(root) / "history" / "entries"}


def binding_table(root):
    """Which element each solved file belongs to. A world calls a file stale without its entry."""
    return state(root) / "bindings" / f"{ASSEMBLY}.json"


def solved_file(result):
    """The solved file among the files of a solve, which a world lists behind its binding table."""
    (path,) = [file for file in result["files"] if file.endswith("/solution")]
    return path


def within(name):
    """A design as an editor session names it, from the world root."""
    return f"{ASSEMBLY}/{name}"


def handshake(root):
    """`ae serve` opens a world only for a client that says it knows worlds."""
    name = json.loads((state(root) / "format.json").read_bytes())["world"]
    return {"ae": {"worldFormat": 2, "world": name, "assembly": ASSEMBLY}}
