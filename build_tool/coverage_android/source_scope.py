"""Normalize public Gradle component models against frozen Git snapshots."""

import json
import os
from pathlib import Path
import subprocess
import sys

from .identity import digest, durable_json, freeze_repository, git, verify_repository
from .paths import SDK_ROOT, SERVER_ROOT

sys.path.insert(0, str(SERVER_ROOT))
from ioscoverage.storage.android_source_scope import validate, FORMAT

SCRIPT = SDK_ROOT / 'gradle/source_scope.init.gradle'


def exporter_identity():
    """Freeze the exact model exporter and normalizer used for this invocation."""
    return dict(init_sha256=digest(SCRIPT.read_bytes()), normalizer_sha256=digest(Path(__file__).read_bytes()))


def snapshots_for(repository):
    """Retain the same fixed nested-root ownership as the production bundle."""
    result = []
    def visit(snapshot):
        result.append(snapshot)
        for child in snapshot['children'].values(): visit(child)
    visit(repository)
    return result


def normalize(raw, repository, *, source_index=None, root_ids=None):
    """Separate model membership from actual compiler observations and reject ambiguity."""
    verify_repository(repository)
    snapshots = snapshots_for(repository)
    main_path = Path(repository['root'])
    for item in raw['components']:
        directory = Path(item['directory']).resolve()
        location = Path(git(directory, 'rev-parse', '--show-toplevel').decode().strip()).resolve()
        if not any(Path(s['root']) == location for s in snapshots):
            snapshots.extend(snapshots_for(freeze_repository(location)))
    if len({s['root'] for s in snapshots}) != len(snapshots):
        raise ValueError('ambiguous scope Git roots')
    ids = dict(root_ids or {})
    for snapshot in snapshots:
        location = Path(snapshot['root'])
        if str(location) not in ids:
            relative = location.relative_to(main_path).as_posix() if location.is_relative_to(main_path) else 'independent:' + ','.join(sorted({
                c['module_id'] for c in raw['components'] if Path(c['directory']).resolve().is_relative_to(location)}))
            ids[str(location)] = 'main' if location == main_path else 'embedded-' + digest(relative.encode())[:24]
    roots = [dict(source_root_id=ids[s['root']], kind='main' if s is repository else 'embedded', commit=s['commit']) for s in snapshots]
    components, limitations = [], list(raw['limitations'])
    for component in raw['components']:
        grouped = {}
        for source_set in component['source_sets']:
            for directory in source_set['roots']:
                original = Path(directory)
                path = original.resolve()
                # A symlink input cannot certify which repository owns its files.
                if path != Path(os.path.abspath(original)):
                    raise ValueError('scope source root follows a symlink')
                candidates = [s for s in snapshots if path.is_relative_to(Path(s['root']))]
                if not candidates:
                    if component['role'] == 'app_source':
                        limitations.append('app_source_outside_frozen_roots:'+component['module_id'])
                    continue
                snapshot = max(candidates, key=lambda s:len(s['root']))
                relative = path.relative_to(snapshot['root']).as_posix()
                group = grouped.setdefault(snapshot['root'], dict(source_sets={}, files={}))
                group['source_sets'].setdefault(source_set['name'], set()).add(relative)
                for filename, sha in snapshot['files'].items():
                    if filename == relative or relative == '.' or filename.startswith(relative + '/'):
                        if sha.startswith('symlink:'):
                            # No following links, and no completeness claim over
                            # possible App inputs that escape via a fixed link.
                            if component['role'] == 'app_source':
                                limitations.append('app_source_symlink:'+component['module_id'])
                            continue
                        if component['role'] != 'app_source':
                            group['files'][filename] = sha
        for root, group in sorted(grouped.items()):
            snapshot = next(s for s in snapshots if s['root'] == root)
            components.append(dict(module_id=component['module_id'], source_root_id=ids[root],
                commit=snapshot['commit'], name=component['name']+'@'+ids[root], variant=component['variant'],
                role=component['role'], source_sets=[dict(name=name, roots=sorted(paths)) for name,paths in sorted(group['source_sets'].items())],
                files=[dict(path=path, sha256=sha) for path,sha in sorted(group['files'].items())]))
    compiler_inputs = [dict(source_root_id=s['source_root_id'], module_id=s['module_id'], path=s['path'], sha256=s['sha256'])
                       for s in (source_index or {}).get('files', [])]
    app_roots={}
    for component in components:
        if component['role']=='app_source':
            app_roots.setdefault(component['source_root_id'],set()).update(
                p for group in component['source_sets'] for p in group['roots'])
    for component in components:
        if component['role']!='app_source':
            component['files']=[f for f in component['files'] if not any(
                p=='.' or f['path']==p or f['path'].startswith(p+'/') for p in app_roots.get(component['source_root_id'],()))]
    generated={r['source_root_id'] for r in (source_index or {}).get('roots',[]) if r['kind']=='generated'}
    for item in compiler_inputs:
        if item['source_root_id'] not in generated and not any(
            p=='.' or item['path']==p or item['path'].startswith(p+'/') for p in app_roots.get(item['source_root_id'],())):
            limitations.append('observed_app_input_outside_model:'+item['module_id'])
    result = dict(format=FORMAT, schema_version=1, git_sha=repository['commit'], app_module=raw['app_project'],
        application_id=raw['application_id'],
        variant=raw['variant'], toolchain=raw['toolchain'], exporter=exporter_identity(),
        app_inputs_complete=not limitations, limitations=sorted(set(limitations)),
        roots=sorted(roots, key=lambda r:r['source_root_id']), components=sorted(components, key=lambda c:(c['module_id'],c['name'])),
        compiler_inputs=sorted(compiler_inputs, key=lambda s:(s['source_root_id'],s['path'])))
    validate(result, git_sha=repository['commit'], app_module=raw['app_project'], variant=raw['variant'], source_index=source_index)
    for snapshot in snapshots: verify_repository(snapshot)
    return result


def export(repository_path, *, app_project, variant, gradle, work, expected_commit):
    """Run the independent configuration-only task in a clean fixed checkout."""
    repository = freeze_repository(repository_path)
    if repository['commit'] != expected_commit:
        raise ValueError('scope checkout is not the requested fixed commit')
    work = Path(work)
    if work.resolve().is_relative_to(Path(repository['root'])):
        raise ValueError('scope work must be outside the source checkout')
    work.mkdir(mode=0o700, parents=True, exist_ok=False)
    identity = exporter_identity()
    request = dict(app_project=app_project, variant=variant, output=str((work/'gradle-source-scope.json').resolve()))
    durable_json(work/'scope-request.json', request)
    subprocess.run([str(Path(gradle).resolve()), '--no-configuration-cache', '--no-build-cache',
                    '-I', str(SCRIPT), '-Dcoverage.scope.request='+str((work/'scope-request.json').resolve()),
                    ':coverageScopeExport'], cwd=repository['root'], check=True)
    if exporter_identity() != identity:
        raise ValueError('scope exporter changed during Gradle configuration')
    raw = json.loads((work/'gradle-source-scope.json').read_bytes())
    if raw['app_project'] != app_project or raw['variant'] != variant:
        raise ValueError('scope Gradle target changed')
    result = normalize(raw, repository)
    durable_json(work/'source-scope.json', result)
    return result
