begin;

create function public.diary_reschedule_lesson(
  lesson uuid, new_start timestamptz, new_end timestamptz, new_room text
) returns void language plpgsql set search_path = '' as $$
declare
  current_lesson public.lessons%rowtype;
  teacher uuid;
begin
  if not diary_private.is_admin() then raise exception 'Доступ запрещён' using errcode = '42501'; end if;
  if new_start is null or new_end is null or new_end <= new_start or new_room is null or
    length(new_room) > 100 or extract(isodow from new_start at time zone 'Asia/Bishkek') > 5 or
    (new_start at time zone 'Asia/Bishkek')::date <> (new_end at time zone 'Asia/Bishkek')::date then
    raise exception 'Укажите время начала и конца в пределах одного буднего дня' using errcode = '22023';
  end if;
  perform pg_catalog.pg_advisory_xact_lock(pg_catalog.hashtext('diary.publish_week'));
  select * into current_lesson from public.lessons l where l.id = lesson for update;
  if not found then raise exception 'Занятие не найдено' using errcode = '22023'; end if;

  if (current_lesson.starts_at, current_lesson.ends_at) is distinct from (new_start, new_end)
    and (new_start < now() or current_lesson.starts_at < now()
      or exists (select 1 from public.marks m where m.lesson_id = lesson)
      or exists (select 1 from public.mark_audit h where h.lesson_id = lesson)) then
    raise exception 'Время можно менять у предстоящих занятий без записей в журнале' using errcode = '23514';
  end if;

  select a.teacher_id into teacher from public.assignments a where a.id = current_lesson.assignment_id;
  if exists (
    select 1 from public.lessons l join public.assignments a on a.id = l.assignment_id
    where l.id <> lesson and l.starts_at < new_end and l.ends_at > new_start
      and (l.group_id = current_lesson.group_id or a.teacher_id = teacher or
        (trim(new_room) <> '' and lower(trim(l.room)) = lower(trim(new_room))))
  ) then
    raise exception 'Есть пересечение по группе, преподавателю или кабинету' using errcode = '23514';
  end if;
  update public.lessons set starts_at = new_start, ends_at = new_end, room = trim(new_room) where id = lesson;
end
$$;
revoke all on function public.diary_reschedule_lesson(uuid,timestamptz,timestamptz,text) from public, anon;
grant execute on function public.diary_reschedule_lesson(uuid,timestamptz,timestamptz,text) to authenticated;

commit;
