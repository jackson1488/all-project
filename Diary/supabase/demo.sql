-- Create demo Auth accounts first with python -m admin.bootstrap demo.
begin;

insert into public.subjects(code,name_ru,name_ky,name_en) values
('MATH','Математика','Математика','Mathematics'),
('COMP','Информатика','Информатика','Computer Science'),
('KY','Кыргызский язык','Кыргыз тили','Kyrgyz'),
('RU','Русский язык','Орус тили','Russian'),
('EN','Английский язык','Англис тили','English'),
('HIST','История','Тарых','History'),
('PHYS','Физика','Физика','Physics'),
('CHEM','Химия','Химия','Chemistry'),
('BIO','Биология','Биология','Biology'),
('GEO','География','География','Geography'),
('ECON','Экономика','Экономика','Economics'),
('DES','Дизайн','Дизайн','Design'),
('PE','Физкультура','Дене тарбия','Physical Education'),
('LIT','Литература','Адабият','Literature')
on conflict(code) do nothing;

do $$
begin
  if (select count(*) from auth.users u join public.profiles p on p.id=u.id
      where u.email ~ '^teacher(0[1-9]|1[0-4])@diary[.]example$' and p.role='teacher') <> 14
  then raise exception 'Run python -m admin.bootstrap demo first'; end if;
end $$;

insert into public.groups(code, owner_id)
select 'DEMO-' || lpad(g::text,2,'0'), u.id
from generate_series(1,20) g
join auth.users u on u.email = 'teacher' || lpad(((g-1)%14+1)::text,2,'0') || '@diary.example'
on conflict(code) do nothing;

with names as (
  select array['Айбек','Нурбек','Эрмек','Данияр','Бекзат','Адилет','Алмаз','Мирлан','Ислам','Азамат',
    'Айзирек','Айдана','Алина','Арууке','Бермет','Жанара','Айпери','Мээрим','Назгуль','Нуркыз'] given_names,
    array['Асан','Бек','Иман','Темир','Болот','Султан','Жума','Нур','Тилек','Кубат',
    'Арстан','Канат','Эсен','Марат','Таалай','Акмат','Ишен','Бай','Самат','Дөөлөт',
    'Бакыт','Кайрат','Бекен','Токто','Муса','Ырыс','Максат','Калык','Жолон','Кадыр'] surnames
)
insert into public.students(group_id,student_number,name,account_id)
select g.id, g.code || '-' || lpad(n::text,2,'0'),
  given_names[substring(g.code from 6)::int] || ' ' || surnames[n] ||
  case when substring(g.code from 6)::int > 10 then 'ова' else 'ов' end,
  case when g.code='DEMO-01' and n=1 then (select id from auth.users where email in ('aibek.asanov@diary.example', 'student01@diary.example') order by email limit 1) end
from public.groups g cross join generate_series(1,30) n cross join names
where g.code ~ '^DEMO-(0[1-9]|1[0-9]|20)$'
on conflict(student_number) do nothing;

with subjects as (
  select id,row_number() over(order by code) n
  from public.subjects where code in ('MATH','COMP','KY','RU','EN','HIST','PHYS','CHEM','BIO','GEO','ECON','DES','PE','LIT')
)
insert into public.assignments(teacher_id,group_id,subject_id)
select u.id,g.id,s.id from public.groups g cross join subjects s
join auth.users u on u.email='teacher' || lpad(s.n::text,2,'0') || '@diary.example'
where g.code ~ '^DEMO-(0[1-9]|1[0-9]|20)$'
on conflict(group_id,subject_id) do nothing;

with timetable as (
  select a.id assignment_id,a.group_id,
    (((date '2026-12-14' + week*7 + plan.slot/6) + time '08:00') at time zone 'Asia/Bishkek')
    + make_interval(mins => (plan.slot%6)*80) starts_at,
    (200+slots.subject_no)::text room, week
  from generate_series(-2,1) week cross join public.assignments a
  join public.groups g on g.id=a.group_id and g.code ~ '^DEMO-(0[1-9]|1[0-9]|20)$'
  join public.subjects s on s.id=a.subject_id
  join lateral (select substring(g.code from 6)::int group_no,
    array_position(array['MATH','COMP','KY','RU','EN','HIST','PHYS','CHEM','BIO','GEO','ECON','DES','PE','LIT'],s.code) subject_no) slots
  on slots.subject_no is not null
  cross join lateral (select (slots.subject_no+slots.group_no-2)%14 + ((slots.group_no-1)/10)*14 slot) plan
)
insert into public.lessons(assignment_id,group_id,starts_at,ends_at,room)
select assignment_id,group_id,starts_at,starts_at+interval '70 minutes',room from timetable
on conflict(assignment_id,starts_at) do nothing;

insert into public.marks(lesson_id,student_id,group_id,grade,attendance)
select l.id,s.id,s.group_id,
  case when scores.n%10 <> 0 then 2+(scores.n/10)%4 end,
  case when scores.n%10 = 0 then 'absent'::public.attendance_state else 'present'::public.attendance_state end
from public.lessons l join public.students s on s.group_id=l.group_id
cross join lateral (
  select get_byte(decode(md5(s.student_number || l.starts_at::text),'hex'),0)::int n
) scores
where s.student_number ~ '^DEMO-[0-9]{2}-[0-9]{2}$'
  and l.starts_at >= '2026-11-30 00:00:00+06' and l.starts_at < '2026-12-16 00:00:00+06'
on conflict(lesson_id,student_id) do nothing;

commit;
