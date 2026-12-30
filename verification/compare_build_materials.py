"""Compare two trusted local releases for the same fixed host commit and variant."""

import argparse
import json
from collections import Counter
from pathlib import Path
from zipfile import ZipFile


def snapshot(path):
    with ZipFile(path) as archive:
        def document(key):
            return json.loads(archive.read(key+'.json'))
        classes = document('class-index')['classes']
        sources = document('source-index')
        chain = document('build-chain')
        scope = document('source-scope')
    # Installation proof, Build ID and exporter code change. Compare the
    # compiler/packaged byte transitions and observed scope independently.
    transitions = {name: [(step['before'], step['after']) for step in steps]
                   for name,steps in chain['transforms'].items()}
    roots = [{k:v for k,v in root.items() if k != 'generation'} for root in sources['roots']]
    generated = {root['source_root_id']: [(task['task'],task['outputs'])
                 for task in root['generation']['tasks']] for root in sources['roots']
                 if root['kind'] == 'generated'}
    scope.pop('exporter')
    return dict(classes=classes, sources=sources['files'], roots=roots, generated=generated,
                transforms=transitions, dex=chain['dex_generated'], modules=chain['pipeline']['modules'],
                exclusions=chain['instrumentation_exclusions'], scope=scope)


def compare(before, after):
    left, right = snapshot(before), snapshot(after)
    changed = [key for key in left if left[key] != right[key]]
    if changed:
        raise ValueError("changed material facts: " + ", ".join(changed))
    classes = left['classes']
    return dict(classes=len(classes), roots=dict(Counter(r['kind'] for r in left['roots'])),
                transformed=len(left['transforms']), generated_dex=len(left['dex']),
                excluded=len(left['exclusions']), precompiled_origins=sum(bool(c['artifact_origins']) for c in classes),
                cross_module=sum(any(m['source_module_id'] and m['source_module_id'] != c['module_id']
                                     for m in c['source_mappings'].values()) for c in classes))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('before', type=Path)
    parser.add_argument('after', type=Path)
    args = parser.parse_args()
    print(json.dumps(compare(args.before,args.after),sort_keys=True))
