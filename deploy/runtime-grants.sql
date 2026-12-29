-- Run with psql as the chozy schema owner after Flyway validate.
-- Example: psql -X -v runtime=chozy_runtime -f deploy/runtime-grants.sql
\set ON_ERROR_STOP on
BEGIN;
SET LOCAL search_path = pg_catalog;
SET LOCAL chozy.grantee = :'runtime';

DO $check$
DECLARE
  grantee name := current_setting('chozy.grantee');
BEGIN
  IF NOT EXISTS (
    SELECT FROM pg_roles WHERE rolname = grantee AND rolcanlogin
      AND NOT (rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls)
  ) OR EXISTS (
    SELECT FROM pg_auth_members WHERE member = (SELECT oid FROM pg_roles WHERE rolname = grantee)
  ) OR has_schema_privilege(grantee, 'chozy', 'CREATE')
    OR has_database_privilege(grantee, current_database(), 'CREATE')
    OR has_table_privilege(grantee, 'chozy.flyway_schema_history', 'DELETE,TRUNCATE,TRIGGER')
    OR has_any_column_privilege(grantee, 'chozy.flyway_schema_history', 'INSERT,UPDATE,REFERENCES')
    OR has_table_privilege(grantee, 'chozy.members', 'DELETE,TRUNCATE,TRIGGER')
    OR has_any_column_privilege(grantee, 'chozy.members', 'INSERT,REFERENCES') THEN
    RAISE EXCEPTION 'A separate, unprivileged runtime login is required';
  END IF;
  IF EXISTS (SELECT FROM chozy.flyway_schema_history WHERE NOT success)
    OR (SELECT array_agg(version::int ORDER BY version::int)
          FROM chozy.flyway_schema_history WHERE version IS NOT NULL)
       IS DISTINCT FROM ARRAY(SELECT generate_series(1, 13)) THEN
    RAISE EXCEPTION 'Expected successful migrations V1 through V13';
  END IF;
END
$check$;

GRANT USAGE ON SCHEMA chozy TO :"runtime";
GRANT SELECT, UPDATE ON chozy.members TO :"runtime";
GRANT SELECT, INSERT, UPDATE ON
  chozy.refresh_tokens, chozy.manual_analysis_jobs, chozy.manual_analysis_reports,
  chozy.member_favorites, chozy.member_notification_settings, chozy.member_notifications
  TO :"runtime";
GRANT SELECT, INSERT ON
  chozy.report_usage_entries, chozy.member_screening_runs, chozy.report_feedback,
  chozy.favorite_sales_results, chozy.favorite_observations
  TO :"runtime";
GRANT INSERT ON chozy.marketing_consent_history TO :"runtime";
GRANT SELECT, INSERT, DELETE ON chozy.screening_results TO :"runtime";
COMMIT;
