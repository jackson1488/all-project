begin;

do $$
begin
  if (select count(*) from public.groups where code ~ '^DEMO-(0[1-9]|1[0-9]|20)$') <> 20 then
    raise exception 'Load the initial Diary demo.sql before expanding the demo roster';
  end if;
end $$;

with group_titles as (
  select * from (values
    ('DEMO-01', 'ПР-101 · Программирование'),
    ('DEMO-02', 'ПР-102 · Программирование'),
    ('DEMO-03', 'ПР-201 · Программирование'),
    ('DEMO-04', 'ПР-202 · Программирование'),
    ('DEMO-05', 'ИС-101 · Информационные системы'),
    ('DEMO-06', 'ИС-102 · Информационные системы'),
    ('DEMO-07', 'ИС-201 · Информационные системы'),
    ('DEMO-08', 'ИС-202 · Информационные системы'),
    ('DEMO-09', 'КС-101 · Компьютерные сети'),
    ('DEMO-10', 'КС-201 · Компьютерные сети'),
    ('DEMO-11', 'ГД-101 · Графический дизайн'),
    ('DEMO-12', 'ГД-102 · Графический дизайн'),
    ('DEMO-13', 'ГД-201 · Графический дизайн'),
    ('DEMO-14', 'ГД-202 · Графический дизайн'),
    ('DEMO-15', 'ЭК-101 · Экономика'),
    ('DEMO-16', 'ЭК-201 · Экономика'),
    ('DEMO-17', 'БУ-101 · Бухгалтерский учёт'),
    ('DEMO-18', 'БУ-201 · Бухгалтерский учёт'),
    ('DEMO-19', 'ТУ-101 · Туризм'),
    ('DEMO-20', 'ТУ-201 · Туризм')
  ) as titles(code, title)
)
update public.groups g set title = t.title
from group_titles t
where g.code = t.code and g.title is distinct from t.title;

with names as (
  select
    array[
      'Айбек','Нурбек','Эрмек','Данияр','Бекзат','Адилет','Алмаз','Мирлан','Ислам','Азамат',
      'Канат','Талант','Самат','Руслан','Улан','Эрлан','Арсен','Тилек','Бакыт','Урмат',
      'Кутман','Нурлан','Алтынбек','Тимур','Арстан','Темир','Болот','Султан','Эмир','Медер',
      'Ильяз','Сыймык','Муса','Чыңгыз','Максат','Дастан','Жоомарт','Кубат','Акжол','Бекболот',
      'Кайрат','Алихан','Нурадил','Тынчтык','Ырысбек','Дөөлөт','Таалай','Эсен','Аскат','Калыс'
    ] as men,
    array[
      'Айзирек','Айдана','Алина','Арууке','Бермет','Жанара','Айпери','Мээрим','Назгүл','Нуркыз',
      'Айжамал','Айгерим','Айнура','Айдай','Нургүл','Жылдыз','Элмира','Каныкей','Нурайым','Сезим',
      'Акылай','Айым','Жаңыл','Бегимай','Бурул','Асылзат','Айчүрөк','Аруузада','Жазгүл','Гүлмира',
      'Гүлназ','Зарина','Камила','Лейла','Мээргүл','Нурдана','Мадина','Айзада','Жыпар','Акбермет',
      'Салтанат','Толгонай','Уулкан','Эркайым','Чолпон','Айсулуу','Аделя','Аижан','Элиза','Нурзат'
    ] as women,
    array[
      'Асан','Абдылда','Абдыкадыр','Абыке','Айдар','Акмат','Алы','Арстан','Баатыр','Байсал',
      'Бек','Болот','Жума','Жээнбек','Иман','Ибраим','Казыбек','Касым','Кожо','Кубат',
      'Кулмат','Мамат','Мамбет','Муса','Нур','Осмон','Өмүр','Садык','Самат','Сулайман',
      'Темир','Токтогул','Төлөн','Тургун','Усен','Шаршен'
    ] as surnames
),
roster as (
  select g.id as group_id, g.code || '-' || lpad(n::text,2,'0') as student_number,
    ((substring(g.code from 6)::int - 1) * 50) + n - 1 as sequence
  from public.groups g cross join generate_series(1,50) n
  where g.code ~ '^DEMO-(0[1-9]|1[0-9]|20)$'
),
named_roster as (
  select group_id, student_number,
    case when sequence % 2 = 0 then men[(sequence / 2) % 50 + 1]
         else women[(sequence / 2) % 50 + 1] end || ' ' ||
    surnames[(((sequence / 2) / 50) + ((sequence / 2) % 50) * 7) % cardinality(surnames) + 1] ||
    case when sequence % 2 = 0 then 'ов' else 'ова' end as name
  from roster cross join names
)
insert into public.students as students(group_id, student_number, name)
select group_id, student_number, name from named_roster
on conflict(student_number) do update set name = excluded.name
where students.group_id = excluded.group_id and students.name is distinct from excluded.name;

insert into public.marks(lesson_id,student_id,group_id,grade,attendance)
select l.id,s.id,s.group_id,
  case when scores.n%10 <> 0 then 2+(scores.n/10)%4 end,
  case when scores.n%10 = 0 then 'absent'::public.attendance_state else 'present'::public.attendance_state end
from public.lessons l join public.students s on s.group_id=l.group_id
cross join lateral (
  select get_byte(decode(md5(s.student_number || l.starts_at::text),'hex'),0)::int n
) scores
where s.student_number ~ '^DEMO-(0[1-9]|1[0-9]|20)-(3[1-9]|4[0-9]|50)$'
  and l.starts_at >= '2026-11-30 00:00:00+06' and l.starts_at < '2026-12-16 00:00:00+06'
on conflict(lesson_id,student_id) do nothing;

commit;
