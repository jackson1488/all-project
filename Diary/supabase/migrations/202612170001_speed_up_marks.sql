begin;

create function diary_private.my_student_id() returns uuid
language sql stable security definer set search_path = '' as $$
  select s.id
  from public.students s
  where s.account_id = (select auth.uid())
$$;

create function diary_private.my_lesson_ids() returns setof uuid
language sql stable security definer set search_path = '' as $$
  select l.id
  from public.assignments a
  join public.lessons l on l.assignment_id = a.id
  where a.teacher_id = (select auth.uid())
$$;

drop policy marks_read on public.marks;
drop policy marks_manage on public.marks;

create policy marks_read on public.marks for select to authenticated using (
  (select diary_private.is_admin())
  or (
    (select diary_private.role_of_user()) = 'teacher'
    and lesson_id in (select diary_private.my_lesson_ids())
  )
  or (
    (select diary_private.role_of_user()) = 'student'
    and student_id = (select diary_private.my_student_id())
  )
);

create policy marks_insert on public.marks for insert to authenticated
with check (diary_private.writes_lesson(lesson_id));

create policy marks_update on public.marks for update to authenticated
using (diary_private.writes_lesson(lesson_id))
with check (diary_private.writes_lesson(lesson_id));

create policy marks_delete on public.marks for delete to authenticated
using (diary_private.writes_lesson(lesson_id));

commit;
