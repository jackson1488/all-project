begin;

-- The stream announces that the journal changed. Clients fetch rows under their own RLS policies.
create table public.diary_sync (
    id boolean primary key default true check (id),
    revision bigint not null default 0
);

insert into public.diary_sync (id) values (true);

alter table public.diary_sync enable row level security;
revoke all on public.diary_sync from public, anon, authenticated;
grant select on public.diary_sync to authenticated;
create policy diary_sync_read on public.diary_sync for select to authenticated
using ((select diary_private.role_of_user()) is not null);

create function diary_private.invalidate_journal() returns trigger
language plpgsql security definer set search_path = '' as $$
begin
    update public.diary_sync set revision = revision + 1 where id;
    return null;
end
$$;

create trigger diary_sync_groups after insert or update or delete on public.groups
for each statement execute function diary_private.invalidate_journal();
create trigger diary_sync_students after insert or update or delete on public.students
for each statement execute function diary_private.invalidate_journal();
create trigger diary_sync_subjects after insert or update or delete on public.subjects
for each statement execute function diary_private.invalidate_journal();
create trigger diary_sync_assignments after insert or update or delete on public.assignments
for each statement execute function diary_private.invalidate_journal();
create trigger diary_sync_lessons after insert or update or delete on public.lessons
for each statement execute function diary_private.invalidate_journal();
create trigger diary_sync_marks after insert or update or delete on public.marks
for each statement execute function diary_private.invalidate_journal();
create trigger diary_sync_profiles after insert or update or delete on public.profiles
for each statement execute function diary_private.invalidate_journal();

alter publication supabase_realtime add table public.diary_sync;

commit;
