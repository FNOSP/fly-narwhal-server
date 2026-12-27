"""Check real-media reports without opening or modifying any media file."""
import argparse
import json
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument('results', type=Path)
parser.add_argument('baselines', nargs='+', type=Path)
args = parser.parse_args()
report = json.loads(args.results.read_text())
baseline = {
    episode['path']: episode
    for path in args.baselines
    for season in json.loads(path.read_text())['seasons']
    for episode in season['episodes']
}
count = 0
for season in report['seasons']:
    for episode in season['episodes']:
        count += 1
        assert episode['status'] == 'COMPLETED' and not episode['errors'], episode['path']
        ranges = episode['creditsSegments']
        assert all(0 <= item['start'] < item['end'] <= episode['duration'] for item in ranges)
        assert all(left['end'] <= right['start'] for left, right in zip(ranges, ranges[1:]))
        legacy = episode['segments']['CREDITS']['segment']
        assert legacy == (ranges[-1] if ranges else None)
        if not season['derivePreviewFromCredits']:
            assert episode['segments']['PREVIEW'].get('action') != 'CREDITS_DERIVED'
        for mode in ('INTRODUCTION', 'RECAP'):
            assert episode['segments'][mode]['segment'] == baseline[episode['path']]['segments'][mode]['segment'], (
                episode['path'], mode)
print(f'{count} episodes verified: completed, bounded/disjoint credits, safe legacy fallback, unchanged intro/recap')
