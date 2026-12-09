# Device benchmark registry / TakimiSU

Persistent comparison baseline for real device feedback. Separate from audit completion percentages and synthetic CI benchmarks. The user explicitly requested retaining submitted results for subsequent comparisons.

| Build | Android API | Workload | Chapter update phase | Successful | Deferred | Failed | Stats median | Reader first decode median |
|---|---:|---|---:|---:|---:|---:|---:|---:|
| [174 / report 01](build-174-report-01.json) | 37 | 1813 titles / 22 sources | 304543 ms | 817 / 45.06% | 913 / 50.36% | 83 / 4.58% | 1387.5 ms (n=2) | 580.5 ms (n=4) |

## Comparison protocol
- Keep a separate immutable sanitized aggregate for each submitted report; use build-N-report-NN.json. Never overwrite a baseline. Append the index row and cross-link AUDIT_HANDOFF.md once per device report. Do not upload original user reports, screenshots, identifiers, source names, links, query text, timestamps or error messages to the repository.
- Record build and Android API, metric definition/scope, sample count, outcome counts, recent sample min/median/max, workload and available settings, aggregate update counts, sampled memory and frame totals. Use null/not available for unknown fields. Existing app reports retain bounded recent samples; do not pretend the median covers total_count.
- Compare like with like: same workload and settings, comparable network/cache/thermal conditions, same measurement boundaries and successful outcomes. Never compare failed backup duration to successful backup duration; separate chapter phase from full worker. Separate typed search from ordinary filter; separate selected-page readiness from first decoded (possibly prefetched) image; separate cold system first frame from process-to-pre-draw. Compare library success/deferred/failure rates before elapsed time; reduced time with fewer completed titles is not improvement.
- Track frame deadline ratio only over frames with reported deadline and state dropped callbacks; no claims of measured FPS or display presentation. Memory maxima are sampled maxima, not true peaks. Separate PSS from Java/native heap and foreground/background. If report lacks a metric, record absent, not zero.
- Multiple measurements from one session are not necessarily independent. Prefer at least 5 successful samples for directional comparison, 10+ with similar conditions before stronger conclusions; no claimed speedup from tiny uncontrolled samples. Use median and ranges; record reasons and settings changes.
- Build 174 was installed manually by user from verified CI artifact; publication failed. This is a device baseline, not evidence newer commits are compiled. Only the aggregate is archived here.
## Schema 3 reports (post-174, not yet device-verified)
- Keep automatic_timings for current version separate from historical_timings. Deduplicate archived samples by their measured version and report provenance; don't treat carried-forward samples as new observations. Preserve historical_library_updates with measured_version_code (including null). The app retains at most two previous buckets per metric; repository records remain immutable.
- Record data_path and conditions distributions/age when available; source_fetch means the source API was invoked, not a guaranteed network miss. Battery temperature is not CPU temperature. Thermal status is an OS category. Record storage cost as process-local instrumentation overhead, not operation duration or disk I/O.
