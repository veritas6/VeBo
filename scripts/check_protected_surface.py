"""Advisory review of changes to shared verification behavior."""
from fnmatch import fnmatchcase
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
CORE = 'core/src/test/kotlin/com/weiboreopen/core/'
APP = 'app/src/test/kotlin/com/weiboreopen/app/'
SURFACES = {
    'Invariants and contracts': ('*PropertyTest.kt', '*ContractTest.kt'),
    'Property harness': (
        'core/src/test/property-support/com/weiboreopen/testing/PropertyTestHarness.kt',
        CORE + 'PropertyTestHarnessTest.kt',
    ),
    'Shared helpers and fakes': (APP + 'ComposeTestWaits.kt', APP + 'ComposeTestWaitsTest.kt',
                                 CORE + 'InMemoryTimelineCache.kt'),
    'Verification scripts': ('scripts/check_guardrails.py', 'scripts/test_check_guardrails.py',
                             'scripts/test_verify_ui_journeys.py', 'scripts/test_verify_emulator_matrix.py',
                             'scripts/check_protected_surface.py'),
    'Root gate': ('build.gradle.kts',),
}


def changed_paths():
    for args in (('diff', '--name-only', '--no-renames', '-z', 'HEAD'),
                 ('ls-files', '--others', '--exclude-standard', '-z')):
        yield from subprocess.check_output(['git', *args], cwd=ROOT).decode().split('\0')


def main(paths):
    files = {Path(p).as_posix() for p in paths or changed_paths() if p}
    touched = False
    for category, patterns in SURFACES.items():
        matches = sorted(p for p in files if any(fnmatchcase(p, pat) for pat in patterns))
        if matches:
            touched = True
            print(category, *matches, sep='\n  ')
    if touched:
        print('[ ] Existing assertions still enforce the same or stronger outcomes.')
        print('[ ] Shared fakes and waits retain their default behavior.')
        print('[ ] Guardrails and verification tasks remain enabled and strict.')
        print('[ ] Failure tests prove the intended fault was triggered.')
    else:
        print('No protected verification paths changed.')
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
