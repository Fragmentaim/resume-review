SELECT pid, now() - query_start AS elapsed, wait_event_type, wait_event,
       pg_blocking_pids(pid) AS blocked_by, query_id, left(query, 240) AS sql
FROM pg_stat_activity
WHERE datname = current_database() AND pid <> pg_backend_pid()
  AND state = 'active' AND (now() - query_start > interval '1 second' OR wait_event_type = 'Lock')
ORDER BY query_start;
