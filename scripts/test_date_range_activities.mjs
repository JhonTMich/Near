// node scripts/test_date_range_activities.mjs
// Weekly activities that only run between two dates: the range itself, overlaps with other
// series, dated changes, the shared view and saves from clients that do not know the columns.
import { freshDatabase, a, b } from './schema_harness.mjs';

const t = await freshDatabase();
const { db, rows, check } = t;
const day = (offset) => `((now() at time zone 'UTC')::date + ${offset})`;
const weekday = (offset) => `extract(isodow from ${day(offset)})::int`;
const starts = async (id, offset) => (await rows(`select count(*)::int n from public.personal_schedule s
  cross join lateral private.schedule_starts_on(s, ${day(offset)}) o where s.id = '${id}'`))[0].n;
try {
  await t.as(a);
  // A class on the weekday of day 7, only from day 7 to day 21: three sessions.
  const [{ id: course }] = await rows(`insert into public.personal_schedule
    (user_id, day_of_week, start_time, end_time, title, starts_on, ends_on)
    values ('${a}', ${weekday(7)}, '09:00', '11:00', 'Curso de enero', ${day(7)}, ${day(21)}) returning id`);
  await t.rejects(db.exec(`insert into public.personal_schedule (user_id, day_of_week, start_time, end_time, title, starts_on, ends_on)
    values ('${a}', ${weekday(1)}, '09:00', '11:00', 'Al revés', ${day(21)}, ${day(7)})`), '23514', 'The range cannot end before it starts');
  await t.rejects(db.exec(`insert into public.personal_schedule (user_id, day_of_week, start_time, end_time, title, one_off_date, starts_on)
    values ('${a}', ${weekday(3)}, '09:00', '11:00', 'Fecha y rango', ${day(3)}, ${day(3)})`), '23514', 'A single-date activity has no range');

  await t.admin();
  check(await starts(course, 0) === 0, 'It does not occur before its first date');
  check(await starts(course, 7) === 1 && await starts(course, 14) === 1 && await starts(course, 21) === 1,
    'It occurs every week from the first date to the last, both included');
  check(await starts(course, 28) === 0, 'The same weekday is free again after the last date');

  // Another series at the same hours fits once the first one has ended, but not inside it.
  await t.as(a);
  await t.rejects(db.exec(`insert into public.personal_schedule (user_id, day_of_week, start_time, end_time, title)
    values ('${a}', ${weekday(7)}, '10:00', '12:00', 'Siempre')`), '23P01', 'An open-ended series overlaps the ranged one');
  await t.rejects(db.exec(`insert into public.personal_schedule (user_id, day_of_week, start_time, end_time, title, starts_on)
    values ('${a}', ${weekday(7)}, '10:00', '12:00', 'Empieza dentro', ${day(21)})`), '23P01', 'A series starting on the last date still overlaps');
  const [{ id: later }] = await rows(`insert into public.personal_schedule (user_id, day_of_week, start_time, end_time, title, starts_on)
    values ('${a}', ${weekday(7)}, '10:00', '12:00', 'Después', ${day(22)}) returning id`);
  check(Boolean(later), 'A series that starts after the range ends is accepted');

  // Dated changes only for dates of the series.
  await t.rejects(db.query(`select * from public.change_schedule_occurrence('${course}', ${day(28)}, 'cancel')`),
    'FM004', 'A date after the range cannot be cancelled');
  await db.query(`select * from public.change_schedule_occurrence('${course}', ${day(14)}, 'cancel')`);
  await t.admin();
  check(await starts(course, 14) === 0 && await starts(course, 7) === 1, 'A date inside the range can be cancelled');
  await t.as(a);
  await db.query(`select * from public.change_schedule_occurrence('${course}', ${day(14)}, 'restore')`);
  await t.admin();
  check(await starts(course, 14) === 1, 'And restored');

  // Old clients upsert without the columns: the range is kept.
  await t.as(a);
  await db.exec(`insert into public.personal_schedule (id, user_id, day_of_week, start_time, end_time, title)
    values ('${course}', '${a}', ${weekday(7)}, '09:00', '11:00', 'Curso (renombrado)')
    on conflict (id) do update set title = excluded.title`);
  check((await rows(`select starts_on is not null and ends_on is not null kept from public.personal_schedule where id = '${course}'`))[0].kept,
    'An upsert without the columns keeps the range');
  // A client that knows them can open the range again.
  await db.exec(`update public.personal_schedule set ends_on = null where id = '${later}'`);
  await t.rejects(db.exec(`update public.personal_schedule set ends_on = null where id = '${course}'`), '23P01',
    'Opening the range is checked against the series after it');

  // The person it is shared with sees the dates.
  await t.as(b);
  const [seen] = await rows(`select starts_on is not null and ends_on is not null ranged from public.effective_personal_schedule where id = '${course}'`);
  check(seen?.ranged === true, 'The shared schedule carries the range');

  // A pending edit made offline saves the range too.
  await t.as(a);
  const [row] = await rows(`select to_jsonb(s) - 'fortnight_span' - 'weekly_span' j from public.personal_schedule s where s.id = '${course}'`);
  const edited = { ...row.j, ends_on: null, starts_on: row.j.starts_on };
  await db.exec(`delete from public.personal_schedule where id = '${later}'`);
  await db.query(`select public.apply_pending_schedule_edit('${a}', '${JSON.stringify([edited]).replaceAll("'", "''")}'::jsonb, '${JSON.stringify({ [course]: row.j }).replaceAll("'", "''")}'::jsonb)`);
  check((await rows(`select ends_on is null opened from public.personal_schedule where id = '${course}'`))[0].opened,
    'A pending edit can open the end of the range');
  console.log(`Date range activities: ${t.checks} checks passed.`);
} finally { await db.close(); }
