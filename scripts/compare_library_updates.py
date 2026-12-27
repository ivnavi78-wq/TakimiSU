"""Compare local TakimiSU diagnostics. Emit only known numeric aggregates, never source IDs or raw reports."""
import argparse
import json
from pathlib import Path

OUTCOMES = ('successful', 'failed', 'skipped', 'deferred', 'unfinished')
RESPONSES = ('title', 'chapters', 'search', 'other')
COUNTERS = ('fetch.title_deadline', 'fetch.call_timeout', 'fetch.socket_timeout', 'deadline.idle')
TIMINGS = ('completed_http_calls', 'successful_after_20s')


def count(row, field, fallback=None):
    value = row.get(field, fallback)
    if type(value) is not int or value < 0:
        raise ValueError('Missing or invalid counter')
    return value


def summarize(report):
    schema = count(report, 'schema')
    update = report['library_update']
    if schema not in (5, 6) or update['scope'] != 'chapter_update_phase':
        raise ValueError('Unsupported report')
    build = count(update, 'measured_version_code')
    if build != count(report, 'version_code'):
        raise ValueError('Stale library update')
    stats = {k: count(update, k) for k in ('queued', 'elapsed_ms', 'source_count', 'title_timeout_ms', *OUTCOMES)}
    if update['status'] != 'completed' or stats['unfinished'] or not stats['queued']:
        raise ValueError('Need a completed, nonempty run')
    if sum(stats[k] for k in OUTCOMES) != stats['queued']:
        raise ValueError('Inconsistent queue')
    rows = update['source_timings']
    if len(rows) != stats['source_count'] or sum(count(row, 'queued') for row in rows) != stats['queued']:
        raise ValueError('Incomplete per-source measurements')
    stats['version_code'] = build
    stats['title_idle_ms'] = count(update, 'title_idle_ms') if schema == 6 else None
    tail = update.get('last_30_percent')
    stats['last_30_ms'] = count(tail, 'duration_ms') if tail and tail.get('duration_ms') is not None else None
    if stats['last_30_ms'] is not None and stats['last_30_ms'] > stats['elapsed_ms']:
        raise ValueError('Invalid tail duration')
    # Schema 5 grouped guest hints with authentication. Count these separately from proven login failures.
    failures = update['failure_reasons']
    stats['http_404'] = count(failures, 'http_404', 0)
    stats['login_hint_404'] = (count(failures, 'http_404_login_hint', 0) if schema == 6
                               else count(update['authentication_reasons'], 'http_404', 0))
    stats['timeout'] = count(failures, 'timeout', 0)
    for name in (*COUNTERS, *('response_404.' + stage for stage in RESPONSES)):
        stats[name] = None
        if schema == 6 or name == 'fetch.title_deadline':
            stats[name] = sum(count(row['remote_failure_details'], name, 0) for row in rows)
    samples = [row.get('fetch_timing') for row in rows]
    for name in TIMINGS:
        stats[name] = None
        if schema == 6 and all(sample and name in sample for sample in samples):
            stats[name] = sum(count(sample, name) for sample in samples)
    return stats


def compare(earlier, later):
    first, last = summarize(earlier), summarize(later)
    a, b = earlier['library_update'], later['library_update']
    # Matching counts cannot establish that both runs touched the same titles or endpoints.
    conditions = ('automatic', 'fetch_details', 'selection_scope', 'library_size', 'source_count', 'queued')
    same = all(a.get(k) is not None and a[k] == b.get(k) for k in conditions)
    same = same and sorted(row['queued'] for row in a['source_timings']) == sorted(row['queued'] for row in b['source_timings'])
    result = {'before': first, 'after': last, 'same_workload_counts': same, 'changes': None}
    if same:
        result['changes'] = {
            key: last[key] - first[key]
            for key in ('elapsed_ms', 'last_30_ms', 'successful', 'failed', 'fetch.title_deadline', 'login_hint_404')
            if None not in (first[key], last[key])
        }
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('before', type=Path)
    parser.add_argument('after', type=Path)
    args = parser.parse_args()
    try:
        print(json.dumps(compare(*(json.loads(path.read_text(encoding='utf8')) for path in (args.before, args.after))), indent=2))
    except (OSError, KeyError, ValueError, AttributeError, TypeError, RecursionError):
        parser.error('Need two complete, consistent reports of schema 5 or 6 measured on the exported builds.')
