-- Rule set 2026.11.29 recognizes requests for personal information paired with scam bait.
begin;

update public.rule_sets set active = false where version <> '2026.11.29';

with next_bundle as (
  select jsonb_set(
    jsonb_set(rule_bundle, '{version}', '"2026.11.29"'::jsonb),
    '{allowedIndicatorCodes}',
    (rule_bundle -> 'allowedIndicatorCodes') ||
      '["personal-information-request", "prize-personal-information-combination"]'::jsonb
  ) as bundle
  from public.rule_sets
  where version = '2026.10.26'
)
insert into public.rule_sets (version, rule_bundle, checksum, active, published_at)
select
  '2026.11.29',
  bundle,
  encode(extensions.digest(bundle::text, 'sha256'), 'hex'),
  true,
  now()
from next_bundle
on conflict (version) do update
  set rule_bundle = excluded.rule_bundle,
      checksum = excluded.checksum,
      active = true;

commit;
