begin;

alter table public.assignments add column active boolean not null default true;
alter table public.lessons
  add column topic text not null default '' check (length(topic) <= 500),
  add column homework text not null default '' check (length(homework) <= 1000);

-- Keep past records intact. Each teacher is assigned to one block of ten groups.
update public.assignments a set active =
  ((substring(g.code from 6)::int - 1) / 10) =
  ((substring(u.email from 8 for 2)::int - 1) % 2)
from public.groups g, auth.users u
where g.id = a.group_id and u.id = a.teacher_id
  and g.code ~ '^DEMO-(0[1-9]|1[0-9]|20)$'
  and u.email ~ '^teacher(0[1-9]|1[0-4])@diary[.]example$';

create function diary_private.limit_teacher_groups() returns trigger
language plpgsql security definer set search_path = '' as $$
begin
  if not new.active then return new; end if;
  perform pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtextextended(new.teacher_id::text,0));
  if (select count(distinct a.group_id) from public.assignments a
      where a.teacher_id = new.teacher_id and a.active and a.id <> new.id
      and a.group_id <> new.group_id) >= 10 then
    raise exception 'A teacher can have up to 10 active groups' using errcode = '23514';
  end if;
  return new;
end $$;
create trigger limit_teacher_groups before insert or update of teacher_id,group_id,active
on public.assignments for each row execute function diary_private.limit_teacher_groups();

create or replace function diary_private.reads_group(target uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select diary_private.is_admin() or case diary_private.role_of_user()
    when 'teacher' then exists(select 1 from public.assignments where group_id = target and teacher_id = auth.uid() and active)
    when 'student' then exists(select 1 from public.students where group_id = target and account_id = auth.uid())
    else false end
$$;

create or replace function diary_private.manages_group(target uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select diary_private.is_admin() or (
    diary_private.role_of_user() = 'teacher' and diary_private.reads_group(target)
    and exists(select 1 from public.groups where id = target and owner_id = auth.uid())
  )
$$;

create or replace function diary_private.writes_assignment(target uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select diary_private.is_admin() or (
    diary_private.role_of_user() = 'teacher' and exists(
      select 1 from public.assignments where id = target and teacher_id = auth.uid() and active
    )
  )
$$;

create or replace function diary_private.my_lesson_ids() returns setof uuid
language sql stable security definer set search_path = '' as $$
  select l.id from public.assignments a join public.lessons l on l.assignment_id = a.id
  where a.teacher_id = (select auth.uid()) and a.active
$$;

drop policy groups_create on public.groups;
drop policy groups_update on public.groups;
drop policy groups_delete on public.groups;
create policy groups_admin on public.groups for all to authenticated
using ((select diary_private.is_admin())) with check ((select diary_private.is_admin()));

create or replace function public.chat_contacts() returns table(id uuid, name text, role public.diary_role)
language sql stable security definer set search_path = '' as $$
  select distinct p.id,p.name,p.role from public.profiles p
  where p.active and p.id <> auth.uid() and case diary_private.role_of_user()
    when 'admin' then p.role = 'teacher'
    when 'teacher' then p.role = 'admin' or (p.role = 'student' and exists(
      select 1 from public.students s join public.assignments a on a.group_id = s.group_id
      where s.account_id = p.id and a.teacher_id = auth.uid() and a.active))
    when 'student' then p.role = 'teacher' and exists(
      select 1 from public.students s join public.assignments a on a.group_id = s.group_id
      where s.account_id = auth.uid() and a.teacher_id = p.id and a.active)
    else false end
  order by p.name
$$;

insert into public.lessons(assignment_id,group_id,starts_at,ends_at,room)
select l.assignment_id,l.group_id,l.starts_at+interval '14 days',l.ends_at+interval '14 days',l.room
from public.lessons l join public.assignments a on a.id=l.assignment_id and a.active
where l.starts_at >= '2026-12-14 00:00:00+06' and l.starts_at < '2026-12-18 00:00:00+06'
on conflict(assignment_id,starts_at) do nothing;

with biology_lessons as (
  select l.id, row_number() over(partition by l.assignment_id order by l.starts_at) as lesson_no
  from public.lessons l join public.assignments a on a.id=l.assignment_id and a.active
  join public.subjects s on s.id=a.subject_id and s.code='BIO'
  join auth.users u on u.id=a.teacher_id and u.email='teacher01@diary.example'
  where l.starts_at >= '2026-12-01 00:00:00+06' and l.starts_at < '2027-01-01 00:00:00+06'
)
update public.lessons l
set topic = (array['Строение клетки','Обмен веществ','Генетика','Экосистемы','Повторение'])[least(b.lesson_no,5)::int],
    homework = (array['Подписать части клетки','Составить схему обмена веществ','Решить две задачи','Описать пищевую цепь','Подготовить вопросы'])[least(b.lesson_no,5)::int]
from biology_lessons b where l.id=b.id and l.topic='' and l.homework='';

commit;
