begin;

create type public.diary_role as enum ('admin','teacher','student');
create type public.attendance_state as enum ('present','absent');

create table public.profiles (
  id uuid primary key references auth.users(id) on delete cascade,
  name text not null check (length(trim(name)) between 1 and 120),
  role public.diary_role not null,
  active boolean not null default true
);
create table public.groups (
  id uuid primary key default gen_random_uuid(),
  code text not null unique check (length(trim(code)) between 1 and 40),
  owner_id uuid references public.profiles(id) on delete set null
);
create table public.students (
  id uuid primary key default gen_random_uuid(),
  group_id uuid not null references public.groups(id) on delete cascade,
  account_id uuid unique references public.profiles(id) on delete set null,
  student_number text unique,
  name text not null check (length(trim(name)) between 1 and 120),
  unique(id, group_id)
);
create table public.subjects (
  id uuid primary key default gen_random_uuid(),
  code text not null unique,
  name_ru text not null,
  name_ky text not null,
  name_en text not null
);
create table public.assignments (
  id uuid primary key default gen_random_uuid(),
  teacher_id uuid not null references public.profiles(id),
  group_id uuid not null references public.groups(id) on delete cascade,
  subject_id uuid not null references public.subjects(id),
  unique(group_id, subject_id), unique(id, group_id)
);
create table public.lessons (
  id uuid primary key default gen_random_uuid(),
  assignment_id uuid not null,
  group_id uuid not null,
  starts_at timestamptz not null,
  ends_at timestamptz not null check (ends_at > starts_at),
  room text not null default '',
  foreign key(assignment_id,group_id) references public.assignments(id,group_id) on delete cascade,
  unique(assignment_id,starts_at), unique(id,group_id)
);
create table public.marks (
  lesson_id uuid not null,
  student_id uuid not null,
  group_id uuid not null,
  grade smallint check (grade between 2 and 5),
  attendance public.attendance_state,
  primary key(lesson_id, student_id),
  foreign key(lesson_id,group_id) references public.lessons(id,group_id) on delete cascade,
  foreign key(student_id,group_id) references public.students(id,group_id) on delete cascade
);
create table public.mark_audit (
  id bigint generated always as identity primary key,
  lesson_id uuid not null,
  student_id uuid not null,
  actor_id uuid references public.profiles(id) on delete set null,
  changed_at timestamptz not null default now(),
  old_value jsonb,
  new_value jsonb
);
create table public.conversations (
  id uuid primary key default gen_random_uuid(),
  teacher_id uuid not null references public.profiles(id),
  other_id uuid not null references public.profiles(id),
  check (teacher_id <> other_id),
  unique(teacher_id, other_id)
);
create table public.messages (
  id uuid primary key default gen_random_uuid(),
  conversation_id uuid not null references public.conversations(id),
  sender_id uuid not null references public.profiles(id),
  body text not null check (length(trim(body)) between 1 and 4000),
  sent_at timestamptz not null default now()
);

create index students_group_idx on public.students(group_id);
create index assignments_teacher_idx on public.assignments(teacher_id);
create index lessons_group_time_idx on public.lessons(group_id,starts_at);
create index marks_student_idx on public.marks(student_id);
create index messages_conversation_time_idx on public.messages(conversation_id,sent_at,id);

create schema diary_private;
revoke all on schema diary_private from public;
grant usage on schema diary_private to authenticated;

create function diary_private.role_of_user() returns public.diary_role
language sql stable security definer set search_path = '' as $$
  select p.role from public.profiles p where p.id = auth.uid() and p.active
$$;
create function diary_private.is_admin() returns boolean
language sql stable set search_path = '' as $$
  select coalesce(diary_private.role_of_user() = 'admin', false)
$$;
create function diary_private.manages_group(target uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select diary_private.is_admin() or (
    diary_private.role_of_user() = 'teacher' and exists (
      select 1 from public.groups where id = target and owner_id = auth.uid()
    )
  )
$$;
create function diary_private.reads_group(target uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select diary_private.manages_group(target) or case diary_private.role_of_user()
    when 'teacher' then exists(select 1 from public.assignments where group_id = target and teacher_id = auth.uid())
    when 'student' then exists(select 1 from public.students where group_id = target and account_id = auth.uid())
    else false end
$$;
create function diary_private.reads_student(target uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists(select 1 from public.students s where s.id = target and (
    diary_private.is_admin() or (
      diary_private.role_of_user() = 'teacher' and diary_private.reads_group(s.group_id)
    ) or (diary_private.role_of_user() = 'student' and s.account_id = auth.uid())
  ))
$$;
create function diary_private.writes_assignment(target uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select diary_private.is_admin() or (
    diary_private.role_of_user() = 'teacher' and exists (
      select 1 from public.assignments where id = target and teacher_id = auth.uid()
    )
  )
$$;
create function diary_private.writes_lesson(target uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists(select 1 from public.lessons where id = target and diary_private.writes_assignment(assignment_id))
$$;
create function diary_private.chat_member(target uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select diary_private.role_of_user() is not null and exists (
    select 1 from public.conversations c where c.id = target and auth.uid() in(c.teacher_id,c.other_id)
  )
$$;
create function diary_private.profile_visible(target uuid) returns boolean
language sql stable security definer set search_path = '' as $$
  select auth.uid() = target or diary_private.is_admin() or (
    diary_private.role_of_user() is not null and (
      exists (select 1 from public.conversations c where
        (c.teacher_id = target and c.other_id = auth.uid()) or
        (c.other_id = target and c.teacher_id = auth.uid()))
      or exists (select 1 from public.assignments a where a.teacher_id = target and diary_private.reads_group(a.group_id))
    )
  )
$$;

create function diary_private.capture_mark() returns trigger
language plpgsql security definer set search_path = '' as $$
begin
  if tg_op = 'UPDATE' and old is not distinct from new then return new; end if;
  insert into public.mark_audit (lesson_id, student_id, actor_id, old_value, new_value)
  values (coalesce(new.lesson_id,old.lesson_id), coalesce(new.student_id,old.student_id), auth.uid(),
    case when tg_op <> 'INSERT' then jsonb_build_object('grade',old.grade,'attendance',old.attendance) end,
    case when tg_op <> 'DELETE' then jsonb_build_object('grade',new.grade,'attendance',new.attendance) end);
  return null;
end $$;
create trigger mark_history after insert or update or delete on public.marks
for each row execute function diary_private.capture_mark();

alter table public.profiles enable row level security;
alter table public.groups enable row level security;
alter table public.students enable row level security;
alter table public.subjects enable row level security;
alter table public.assignments enable row level security;
alter table public.lessons enable row level security;
alter table public.marks enable row level security;
alter table public.mark_audit enable row level security;
alter table public.conversations enable row level security;
alter table public.messages enable row level security;

create policy profiles_read on public.profiles for select to authenticated using (diary_private.profile_visible(id));
create policy groups_read on public.groups for select to authenticated using (diary_private.reads_group(id));
create policy groups_create on public.groups for insert to authenticated with check (
  diary_private.is_admin() or (diary_private.role_of_user() = 'teacher' and owner_id = auth.uid()));
create policy groups_update on public.groups for update to authenticated using (diary_private.manages_group(id))
with check (diary_private.is_admin() or (diary_private.role_of_user() = 'teacher' and owner_id = auth.uid()));
create policy groups_delete on public.groups for delete to authenticated using (diary_private.manages_group(id));
create policy students_read on public.students for select to authenticated using (diary_private.reads_student(id));
create policy students_manage on public.students for all to authenticated using (diary_private.manages_group(group_id))
with check (diary_private.manages_group(group_id));
create policy subjects_read on public.subjects for select to authenticated using (diary_private.role_of_user() is not null);
create policy subjects_manage on public.subjects for all to authenticated using (diary_private.is_admin()) with check (diary_private.is_admin());
create policy assignments_read on public.assignments for select to authenticated using (diary_private.reads_group(group_id));
create policy assignments_manage on public.assignments for all to authenticated using (diary_private.is_admin()) with check (diary_private.is_admin());
create policy lessons_read on public.lessons for select to authenticated using (diary_private.reads_group(group_id));
create policy lessons_manage on public.lessons for all to authenticated using (diary_private.writes_assignment(assignment_id))
with check (diary_private.writes_assignment(assignment_id));
create policy marks_read on public.marks for select to authenticated using (
  diary_private.writes_lesson(lesson_id)
  or (diary_private.role_of_user() = 'student' and diary_private.reads_student(student_id))
);
create policy marks_manage on public.marks for all to authenticated using (diary_private.writes_lesson(lesson_id))
with check (diary_private.writes_lesson(lesson_id));
create policy audit_read on public.mark_audit for select to authenticated using (diary_private.is_admin());
create policy conversations_read on public.conversations for select to authenticated using (diary_private.is_admin() or diary_private.chat_member(id));
create policy messages_read on public.messages for select to authenticated using (diary_private.is_admin() or diary_private.chat_member(conversation_id));
create policy messages_insert on public.messages for insert to authenticated
with check (sender_id = auth.uid() and diary_private.chat_member(conversation_id));

revoke all on public.profiles,public.groups,public.students,public.subjects,public.assignments,public.lessons,
  public.marks,public.mark_audit,public.conversations,public.messages from anon, authenticated;
grant select on public.profiles,public.groups,public.students,public.subjects,public.assignments,public.lessons,
  public.marks,public.mark_audit,public.conversations,public.messages to authenticated;
grant insert,update,delete on public.groups,public.subjects,public.assignments,public.lessons,public.marks to authenticated;
grant insert (id,group_id,student_number,name), update (name,student_number), delete on public.students to authenticated;
grant insert (id,conversation_id,sender_id,body) on public.messages to authenticated;
grant select,insert,update on public.profiles to service_role;
grant select,update on public.students to service_role;

create function public.chat_contacts() returns table(id uuid, name text, role public.diary_role)
language sql stable security definer set search_path = '' as $$
  select distinct p.id,p.name,p.role from public.profiles p
  where p.active and p.id <> auth.uid() and case diary_private.role_of_user()
    when 'admin' then p.role = 'teacher'
    when 'teacher' then p.role = 'admin' or (p.role = 'student' and exists(
      select 1 from public.students s join public.assignments a on a.group_id = s.group_id
      where s.account_id = p.id and a.teacher_id = auth.uid()))
    when 'student' then p.role = 'teacher' and exists(
      select 1 from public.students s join public.assignments a on a.group_id = s.group_id
      where s.account_id = auth.uid() and a.teacher_id = p.id)
    else false end
  order by p.name
$$;
create function public.open_chat(contact_id uuid) returns uuid
language plpgsql security definer set search_path = '' as $$
declare contact_role public.diary_role; result uuid;
begin
  select role into contact_role from public.chat_contacts() where id = contact_id;
  if contact_role is null then raise exception 'Contact unavailable' using errcode = '42501'; end if;
  insert into public.conversations (teacher_id,other_id) values (
    case when contact_role = 'teacher' then contact_id else auth.uid() end,
    case when contact_role = 'teacher' then auth.uid() else contact_id end
  )
  on conflict(teacher_id,other_id) do update set other_id = excluded.other_id returning id into result;
  return result;
end $$;
revoke all on function public.chat_contacts(), public.open_chat(uuid) from public, anon;
grant execute on function public.chat_contacts(), public.open_chat(uuid) to authenticated;

alter publication supabase_realtime add table public.messages;
commit;
