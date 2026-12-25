"""Run checks that share nothing side by side, and report every one that fails."""

from concurrent.futures import ProcessPoolExecutor
import contextlib
import functools
import io
import multiprocessing
import os
import sys
import time
import traceback

from fixture_publication import private_site


def on_private_site(check, runtime, target, *rest):
    """Run the check of `(runtime, site, ...)` on a copy of the site of its own."""
    with private_site(target) as site:
        check(runtime, site, *rest)


def name_of(check):
    """The function's name, with the case it was given when one function checks several."""
    if not isinstance(check, functools.partial):
        return check.__name__
    if check.args and callable(check.args[0]):
        # A wrapper that gives the check in its first argument a site.
        return name_of(check.args[0])
    cases = [argument for argument in check.args if isinstance(argument, str)]
    return name_of(check.func) + "".join(f" [{case}]" for case in cases)


def worker_count():
    """What the caller allows in AE_PLAN_WORKERS, or one for each processor, up to 8."""
    allowed = os.environ.get("AE_PLAN_WORKERS")
    return max(1, int(allowed)) if allowed else min(8, os.cpu_count() or 1)


def part_of(checks, part):
    """Every check without a part, or for "2/3" the second, fifth, eighth and so on. The parts from
    1/n to n/n hold every check once between them."""
    if not part:
        return list(checks)
    number, count = map(int, part.split("/"))
    if not 1 <= number <= count:
        raise ValueError(f"no such part: {part}")
    return list(checks)[number - 1 :: count]


def _captured(check):
    """What the check printed, why it failed or nothing, and its seconds."""
    said = io.StringIO()
    started = time.monotonic()
    failure = None
    with contextlib.redirect_stdout(said):
        try:
            check()
        except (Exception, SystemExit):
            failure = traceback.format_exc()
    return said.getvalue(), failure, time.monotonic() - started


def run_checks(checks, workers=None):
    """Run the checks, each in a process of the pool, and print them in the order given. With a part
    such as "1/2" in AE_PLAN_PART, run that part of them alone.

    A failure does not stop the others. Each check has to be a function of a module or a partial of
    one, since another process looks it up by name.
    """
    part = os.environ.get("AE_PLAN_PART")
    whole, checks = len(checks), part_of(checks, part)
    context = multiprocessing.get_context("spawn")
    failed = []
    with ProcessPoolExecutor(workers or worker_count(), mp_context=context) as pool:
        running = [(name_of(check), pool.submit(_captured, check)) for check in checks]
        for name, result in running:
            said, failure, seconds = result.result()
            print(said, end="")
            print(f"{name}: {'failed' if failure else 'passed'} in {seconds:.0f} s", flush=True)
            if failure:
                failed.append(name)
                print(failure, file=sys.stderr, flush=True)
    if failed:
        raise SystemExit(f"{len(failed)} of {len(running)} checks failed: {', '.join(failed)}")
    print(f"{len(running)} checks passed" + (f", part {part} of {whole}" if part else ""))
