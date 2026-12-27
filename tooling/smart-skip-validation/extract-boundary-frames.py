import json
import subprocess
import sys
from pathlib import Path

root = Path('/home/admin/narwhal-build/smart-skip-validation-20261226')
(root / 'frames').mkdir(exist_ok=True)
data = json.loads((root / (sys.argv[1] if len(sys.argv) > 1 else 'verified-results.json')).read_text())
for season in data['seasons']:
    for episode in season['episodes']:
        if episode['number'] != 1 and not (season['id'] == 'wandavision-s01-postcredits' and episode['number'] in (7, 9)):
            continue
        times = []
        if not episode['creditsSegments']:
            continue
        for credits in episode['creditsSegments']:
            times += [max(0, credits['start'] - 2), credits['start'] + 5,
                      max(credits['start'], credits['end'] - 5)]
        if season['id'] == 'fallout-s01':
            times += [4120, 4160]
        for left, right in zip(episode['creditsSegments'], episode['creditsSegments'][1:]):
            if right['start'] > left['end']:
                times.append((left['end'] + right['start']) / 2)
        if episode['duration'] - episode['creditsSegments'][-1]['end'] > 15:
            times.append((episode['duration'] + episode['creditsSegments'][-1]['end']) / 2)
        for index, timestamp in enumerate(times):
            output = root / 'frames' / f'{season["id"]}-ep{episode["number"]}-{index}-{timestamp:.0f}.jpg'
            subprocess.run(['ffmpeg', '-nostdin', '-loglevel', 'error', '-ss', str(timestamp),
                            '-i', episode['path'], '-map', '0:v:0', '-frames:v', '1',
                            '-vf', 'scale=480:-2', '-y', str(output)], check=True, timeout=30)
print('frame extraction complete')
