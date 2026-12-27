import json
import unittest
from compare_library_updates import compare, summarize


def example(version=213, schema=6):
    update = dict(scope='chapter_update_phase', status='completed', automatic=True, fetch_details=False,
                  selection_scope='library_categories', measured_version_code=version, queued=3, library_size=3,
                  successful=1, skipped=0, failed=2, deferred=0, unfinished=0, elapsed_ms=24000,
                  title_timeout_ms=120000, title_idle_ms=35000, last_30_percent=dict(duration_ms=20000),
                  failure_reasons=dict(timeout=1, http_404_login_hint=1), authentication_reasons={},
                  source_count=1, source_timings=[dict(queued=3, remote_failure_details={
                      'response_404.chapters': 2, 'fetch.title_deadline': 1, 'deadline.idle': 1,
                  }, fetch_timing=dict(completed_http_calls=10, successful_after_20s=1))])
    return dict(schema=schema, version_code=version, library_update=update)


class CompareTests(unittest.TestCase):
    def test_guest_hint_and_retry_are_not_separate_failed_titles(self):
        before = example(202, 5)
        old = before['library_update']
        old['failure_reasons'] = {'authentication': 1, 'timeout': 1}
        old['authentication_reasons'] = {'http_404': 1}
        old['last_30_percent']['duration_ms'] = 21500
        report = compare(before, example())
        self.assertEqual(0, report['changes']['login_hint_404'])
        self.assertEqual(-1500, report['changes']['last_30_ms'])
        self.assertIsNone(report['before']['response_404.chapters'])
        self.assertIsNone(report['before']['title_idle_ms'])
        self.assertEqual(2, report['after']['response_404.chapters'])
        self.assertEqual(1, report['after']['login_hint_404'])
        self.assertEqual(1, report['after']['timeout'])

    def test_missing_timing_is_not_zero(self):
        doc = example()
        doc['library_update']['source_timings'][0]['fetch_timing'] = None
        doc['library_update']['last_30_percent'] = None
        result = compare(example(), doc)
        self.assertIsNone(result['after']['successful_after_20s'])
        self.assertNotIn('last_30_ms', result['changes'])

    def test_incomparable_load_and_private_fields(self):
        doc = example()
        row = doc['library_update']
        row['selection_scope'] = 'private-fixture'
        row['source_timings'][0]['remote_failure_details']['private-fixture'] = 91
        result = compare(example(), doc)
        self.assertIsNone(result['changes'])
        self.assertNotIn('private-fixture', json.dumps(result))

    def test_reject_partial_stale_or_inconsistent_measurements(self):
        for field, value in [('status', 'cancelled'), ('unfinished', 1), ('failed', 0), ('queued', True),
                             ('source_count', 2), ('measured_version_code', 202), ('elapsed_ms', -1)]:
            with self.subTest(field=field), self.assertRaises(ValueError):
                doc = example()
                doc['library_update'][field] = value
                summarize(doc)


if __name__ == '__main__':
    unittest.main()
