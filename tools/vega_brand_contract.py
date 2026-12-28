"""Shared product art for every Vega runtime and regional edition.

The RN 0.72 profile is a build-toolchain overlay, never a second artwork or UI
source tree. Keep this list explicit: a working-tree brand update must be
staged even before its new files have been added to Git.
"""
from pathlib import Path
import shutil
import tomllib


VEGA_BRAND_FILES = (
    'assets/image/buzin_launcher.png',
    'src/assets/buzin_banner.png',
    'src/assets/buzin_mark.png',
    'src/assets/buzin_solutions_logo_registered.png',
    'src/assets/buzin_solutions_logo_light_registered.png',
    'src/BrandTheme.tsx',
    'src/App.tsx',
    'src/SettingsScreen.tsx',
    'src/i18n/fireosKeys.json',
    'src/i18n/fireosStrings.json',
)

PACKAGED_BRAND_FILES = {
    'assets/image/buzin_launcher.png': 'assets/image/buzin_launcher.png',
    **{f'src/assets/{filename}': f'bundle/assets/src/assets/{filename}' for filename in (
        'buzin_mark.png', 'buzin_solutions_logo_registered.png', 'buzin_solutions_logo_light_registered.png')},
}


def check_manifest_icon(manifest):
    if manifest.get('package', {}).get('icon') != '@image/buzin_launcher.png':
        raise RuntimeError('Every Vega edition must retain the approved launcher icon')


def verify_staged_brand(source, project):
    """Reject a regional or runtime overlay that substitutes branded sources."""
    source, project = Path(source), Path(project)
    for relative in VEGA_BRAND_FILES:
        original, staged = source / relative, project / relative
        if not original.is_file() or not staged.is_file() or original.read_bytes() != staged.read_bytes():
            raise RuntimeError(f'Vega edition is missing or changed shared brand source: {relative}')
    check_manifest_icon(tomllib.loads((project / 'manifest.toml').read_text(encoding='utf-8')))


def stage_brand_files(source, project):
    """Overlay only canonical branded sources, never a per-edition variant."""
    source, project = Path(source), Path(project)
    for relative in VEGA_BRAND_FILES:
        original, staged = source / relative, project / relative
        if not original.is_file():
            raise RuntimeError(f'Missing canonical Vega brand source: {relative}')
        staged.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(original, staged)
    verify_staged_brand(source, project)


def verify_packaged_brand(project, extract):
    """Check the actual archive entry bytes (SDK extractor passed by caller)."""
    for relative, entry in PACKAGED_BRAND_FILES.items():
        if extract(entry) != (Path(project) / relative).read_bytes():
            raise RuntimeError(f'Vega package artwork differs from canonical shared source: {entry}')
