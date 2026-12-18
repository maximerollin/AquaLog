-- Who did a Tâche (#101). In a shared Aquarium the Chronologie says who resolved each Occurrence. created_by
-- cannot tell: an Occurrence is created by whoever resolved the one before it. resolved_by records the
-- participant who last set its resolution, and is emptied when the Occurrence becomes pending again.
--
-- apply_sync_operation runs a Member's write as the tenant: it only replaces request.jwt.claim.sub. The
-- participant who sent the request stays in request.jwt.claims, which is read first. Like created_by, the
-- column is emptied when that account is deleted: the Chronologie then says « Ancien participant ».
--
-- Apps from before this migration neither push nor pull the column: their writes still set it here.

alter table public.task_occurrences
    add column resolved_by uuid references auth.users(id) on delete set null;

-- Before this migration only the owner could have resolved an Occurrence in all but a few test Aquariums:
-- whoever created it is the closest guess. Empty when that account is gone.
update public.task_occurrences
set resolved_by = created_by
where resolution is not null;

create function public.track_occurrence_resolver()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_requester uuid;
begin
    if new.resolution is null then
        new.resolved_by := null;
        return new;
    end if;
    if tg_op = 'UPDATE'
        and new.resolution is not distinct from old.resolution
        and new.resolved_at_epoch_millis is not distinct from old.resolved_at_epoch_millis then
        return new;
    end if;
    v_requester := coalesce(
        nullif(pg_catalog.current_setting('request.jwt.claims', true), '')::jsonb ->> 'sub',
        nullif(pg_catalog.current_setting('request.jwt.claim.sub', true), '')
    )::uuid;
    new.resolved_by := (select u.id from auth.users u where u.id = v_requester);
    return new;
end;
$$;

revoke all on function public.track_occurrence_resolver() from public, anon, authenticated;

create trigger task_occurrences_track_resolver
before insert or update on public.task_occurrences
for each row execute function public.track_occurrence_resolver();
