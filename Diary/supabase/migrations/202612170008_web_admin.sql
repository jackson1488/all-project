begin;

alter table public.students add column enrollment_ended_at timestamptz;
alter table public.assignments drop constraint assignments_group_id_subject_id_key;
create unique index assignments_current_subject on public.assignments (group_id, subject_id) where active;

create or replace function diary_private.reads_group(target uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select diary_private.is_admin() or case diary_private.role_of_user()
    when 'teacher' then exists(
      select 1 from public.assignments where group_id = target and teacher_id = auth.uid() and active)
    when 'student' then exists(
      select 1 from public.students where group_id = target and account_id = auth.uid() and enrollment_ended_at is null)
    else false end
$$;

create or replace function public.chat_contacts() returns table(id uuid, name text, role public.diary_role)
language sql stable security definer set search_path = '' as $$
  select distinct p.id,p.name,p.role from public.profiles p
  where p.active and p.id <> auth.uid() and case diary_private.role_of_user()
    when 'admin' then p.role = 'teacher'
    when 'teacher' then p.role = 'admin' or (p.role = 'student' and exists(
      select 1 from public.students s join public.assignments a on a.group_id = s.group_id
      where s.account_id = p.id and s.enrollment_ended_at is null and a.teacher_id = auth.uid() and a.active))
    when 'student' then p.role = 'teacher' and exists(
      select 1 from public.students s join public.assignments a on a.group_id = s.group_id
      where s.account_id = auth.uid() and s.enrollment_ended_at is null and a.teacher_id = p.id and a.active)
    else false end
  order by p.name
$$;

create function public.diary_end_enrollment(student uuid) returns void
language plpgsql security definer set search_path = '' as $$
begin
  if not diary_private.is_admin() then raise exception 'Доступ запрещён' using errcode = '42501'; end if;
  update public.students set enrollment_ended_at = now()
  where id = student and enrollment_ended_at is null;
end
$$;
revoke all on function public.diary_end_enrollment(uuid) from public, anon;
grant execute on function public.diary_end_enrollment(uuid) to authenticated;

create function public.diary_end_assignment(assignment uuid) returns void
language plpgsql set search_path = '' as $$
begin
  if not diary_private.is_admin() then raise exception 'Доступ запрещён' using errcode = '42501'; end if;
  perform pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtext('diary.publish_week'));
  update public.assignments set active = false where id = assignment and active;
  delete from public.lessons l where l.assignment_id = assignment and l.starts_at > now()
    and not exists (select 1 from public.marks m where m.lesson_id = l.id)
    and not exists (select 1 from public.mark_audit h where h.lesson_id = l.id);
end
$$;
revoke all on function public.diary_end_assignment(uuid) from public, anon;
grant execute on function public.diary_end_assignment(uuid) to authenticated;

grant insert on public.students to service_role;

create function public.diary_update_account(account_id uuid, display_name text, enabled boolean)
returns void language plpgsql set search_path = '' as $$
begin
  update public.profiles p set name = display_name, active = enabled
  where p.id = account_id and p.role in ('teacher', 'student');
  update public.students s set name = display_name where s.account_id = diary_update_account.account_id;
end
$$;
revoke all on function public.diary_update_account(uuid,text,boolean) from public, anon, authenticated;
grant execute on function public.diary_update_account(uuid,text,boolean) to service_role;

create function diary_private.check_enrollment_mark() returns trigger
language plpgsql security definer set search_path = '' as $$
begin
  if exists (
    select 1 from public.students s join public.lessons l on l.id = new.lesson_id
    where s.id = new.student_id and l.starts_at > s.enrollment_ended_at
      and not exists (select 1 from public.marks m where m.student_id = new.student_id and m.lesson_id = new.lesson_id)
  ) then
    raise exception 'Занятие после завершения зачисления' using errcode = '23514';
  end if;
  return new;
end
$$;
create trigger diary_mark_enrollment before insert or update on public.marks
for each row execute function diary_private.check_enrollment_mark();

create table public.diary_week_slots (
  id uuid primary key default gen_random_uuid(),
  assignment_id uuid not null references public.assignments(id) on delete cascade,
  weekday smallint not null check (weekday between 1 and 5),
  start_time time not null,
  end_time time not null check (end_time > start_time and end_time < time '24:00'),
  room text not null default '' check (length(room) <= 100),
  unique(assignment_id, weekday, start_time)
);
alter table public.diary_week_slots enable row level security;
revoke all on public.diary_week_slots from public, anon;
grant select, insert, update, delete on public.diary_week_slots to authenticated;
create policy diary_week_slots_admin on public.diary_week_slots for all to authenticated
using ((select diary_private.is_admin())) with check ((select diary_private.is_admin()));

create function public.diary_publish_week(first_day date, last_day date, groups_selected uuid[], preview boolean)
returns integer language plpgsql set search_path = '' as $$
declare
  planned jsonb;
  inserted integer;
begin
  if not diary_private.is_admin() then raise exception 'Доступ запрещён' using errcode = '42501'; end if;
  if first_day is null or last_day is null or last_day < first_day or last_day - first_day > 90
    or coalesce(cardinality(groups_selected), 0) = 0 or preview is null then
    raise exception 'Выберите группы и период до 91 дня' using errcode = '22023';
  end if;
  if not preview then
    perform pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtext('diary.publish_week'));
  end if;

  select coalesce(jsonb_agg(to_jsonb(p)), '[]'::jsonb) into planned
  from (
    select a.id as assignment_id, a.group_id, a.teacher_id, s.room,
           (d.day::date + s.start_time) at time zone 'Asia/Bishkek' as starts_at,
           (d.day::date + s.end_time) at time zone 'Asia/Bishkek' as ends_at
    from public.diary_week_slots s
    join public.assignments a on a.id = s.assignment_id and a.active
    join public.profiles p on p.id = a.teacher_id and p.active and p.role = 'teacher'
    cross join pg_catalog.generate_series(first_day::timestamp, last_day::timestamp, interval '1 day') d(day)
    where a.group_id = any(groups_selected) and extract(isodow from d.day) = s.weekday
  ) p;

  if exists (
    with slots as (
      select * from jsonb_to_recordset(planned) as s(
        assignment_id uuid, group_id uuid, teacher_id uuid, room text, starts_at timestamptz, ends_at timestamptz)
    ), existing as (
      select l.assignment_id, l.group_id, a.teacher_id, l.room, l.starts_at, l.ends_at
      from public.lessons l join public.assignments a on a.id = l.assignment_id
      where l.ends_at > first_day::timestamp at time zone 'Asia/Bishkek'
        and l.starts_at < (last_day + 1)::timestamp at time zone 'Asia/Bishkek'
      union all select * from slots
    )
    select 1 from slots s join existing e on
      s.starts_at < e.ends_at and e.starts_at < s.ends_at and (
        e.group_id = s.group_id or e.teacher_id = s.teacher_id or
        (trim(s.room) <> '' and lower(trim(s.room)) = lower(trim(e.room)))
      )
      where (e.assignment_id, e.starts_at, e.ends_at, e.room)
        is distinct from (s.assignment_id, s.starts_at, s.ends_at, s.room)
  ) then
    raise exception 'Есть пересечение по группе, преподавателю или кабинету. Проверьте шаблон и опубликованные занятия.'
      using errcode = '23514';
  end if;

  if preview then
    return (select count(*) from jsonb_to_recordset(planned) as p(assignment_id uuid, starts_at timestamptz)
      where not exists (select 1 from public.lessons l where l.assignment_id = p.assignment_id and l.starts_at = p.starts_at));
  end if;
  insert into public.lessons (assignment_id, group_id, starts_at, ends_at, room)
    select p.assignment_id, p.group_id, p.starts_at, p.ends_at, p.room
    from jsonb_to_recordset(planned) as p(assignment_id uuid, group_id uuid, starts_at timestamptz, ends_at timestamptz, room text)
    on conflict (assignment_id, starts_at) do nothing;
  get diagnostics inserted = row_count;
  return inserted;
end
$$;
revoke all on function public.diary_publish_week(date,date,uuid[],boolean) from public, anon;
grant execute on function public.diary_publish_week(date,date,uuid[],boolean) to authenticated;

commit;
