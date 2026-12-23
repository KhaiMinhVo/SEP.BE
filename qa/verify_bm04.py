"""Count distinct source TC IDs with fresh execution evidence, never JUnit method totals."""
import argparse
import csv
import json
from pathlib import Path
import xml.etree.ElementTree as ET

p = argparse.ArgumentParser()
p.add_argument('--evidence', type=Path, default=Path('qa-evidence'))
p.add_argument('--reports', type=Path, default=Path('target/surefire-reports'))
p.add_argument('--minimum', type=int, default=121)
args = p.parse_args()
manifest = json.loads(Path(__file__).with_name('case-manifest.json').read_text(encoding='utf-8-sig'))
methods = []
for report in args.reports.glob('TEST-*.xml'):
    root = ET.parse(report).getroot()
    for case in root.iter('testcase'):
        methods.append((case.attrib.get('classname', '').split('.')[-1],
                        case.attrib.get('name', ''), case, str(report)))
live = {}
for name in ['live-results.json', 'api-regression-results.json', 'browser-regression-results.json']:
    path = args.evidence / name
    if path.exists():
        for row in json.loads(path.read_text(encoding='utf-8-sig')):
            live[row['id']] = dict(row, evidence=str(path))
perf = args.evidence / 'performance.json'
if perf.exists():
    row = json.loads(perf.read_text(encoding='utf-8-sig'))
    live['TC-038'] = dict(id='TC-038', result=row['result'], observed=json.dumps(row), evidence=str(perf))
rows = []
for source in manifest:
    row = dict(id=source['id'], covers=source['covers'], level=source['level'],
               description=source['description'], result='Not executed', evidence='', mode='none')
    selector = source.get('junitSelector')
    if selector:
        cls, method = selector.split('#')
        matches = [(case, report) for c, name, case, report in methods
                   if c == cls and (name == method or name.startswith(method + '(') or name.startswith(method + '['))]
        if matches:
            skipped = any(case.find('skipped') is not None for case, _ in matches)
            failed = any(case.find('failure') is not None or case.find('error') is not None for case, _ in matches)
            row.update(result='Blocked' if skipped else 'Failed' if failed else 'Passed',
                       mode='JUnit component' if source['level'] == 'Component' else 'Isolated automated test',
                       evidence='; '.join(sorted({report for _, report in matches})))
            # MockMvc + mocked crawler is supporting evidence, not live integration acceptance.
            if cls == 'DataManagerCrawlerControllerTest':
                row.update(result='Supporting only', mode='Mocked crawler transport')
    if source['id'] in live:
        actual = live[source['id']]
        row.update(result=actual['result'], mode='Live staging', evidence=actual['evidence'])
    rows.append(row)
args.evidence.mkdir(parents=True, exist_ok=True)
(args.evidence / 'bm04-mapping-results.json').write_text(json.dumps(rows, indent=2), encoding='utf-8')
with (args.evidence / 'bm04-mapping-results.csv').open('w', newline='', encoding='utf-8-sig') as f:
    w = csv.DictWriter(f, fieldnames=rows[0].keys())
    w.writeheader()
    w.writerows(rows)
executed = {r['id'] for r in rows if r['covers'] != 'N/A' and r['result'] in ('Passed', 'Failed')}
summary = {'minimum': args.minimum, 'distinctBM04Executed': len(executed),
           'countedTCIds': sorted(executed), 'coverageFloorMet': len(executed) >= args.minimum,
           'note': 'Isolated integration results do not establish live staging acceptance. Unmapped cases remain unexecuted.'}
(args.evidence / 'bm04-gate.json').write_text(json.dumps(summary, indent=2), encoding='utf-8')
print(json.dumps(summary, indent=2))
raise SystemExit(0 if summary['coverageFloorMet'] else 1)
