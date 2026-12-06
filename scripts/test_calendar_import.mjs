// Exercises the transactional calendar import with the same RLS and constraints as Supabase.
import { a, b, freshDatabase } from './schema_harness.mjs';

const suite = await freshDatabase();
const id = (value) => `ee000000-0000-0000-0000-${String(value).padStart(12, '0')}`;
try {
  const [{ date, weekday: day, move_on: moveOn, moved_to: movedTo }] = await suite.rows(
    `select (current_date + 7)::text as date, extract(isodow from current_date + 7)::int as weekday,
      (current_date + 14)::text as move_on, (current_date + 15)::text as moved_to`
  );
  const weekly = { id: id(1), day_of_week: day, start_time: '09:00', end_time: '10:00',
    title: 'Clase', location: '', occurrence_exceptions: {
      [date]: { cancelled: true },
      [moveOn]: { date: movedTo, start_time: '14:00', end_time: '15:00' },
    } };
  const single = { id: id(2), day_of_week: day, start_time: '11:00', end_time: '12:00',
    title: 'Reunión', location: '', one_off_date: date };
  const runImport = async (rows) => (await suite.db.query(
    'select id, user_id, title, occurrence_exceptions, one_off_date::text from public.import_personal_schedule($1::jsonb)',
    [JSON.stringify(rows)]
  )).rows;

  await suite.as(a);
  const imported = await runImport([weekly, single]);
  suite.check(imported.length === 2 && imported.every((row) => row.user_id === a), 'both kinds belong to the caller');
  suite.check(imported.find((row) => row.id === weekly.id).occurrence_exceptions[date].cancelled,
    'the cancellation is saved with the batch');
  suite.check(imported.find((row) => row.id === weekly.id).occurrence_exceptions[moveOn].date === movedTo,
    'the moved occurrence is saved with the batch');
  suite.check(imported.find((row) => row.id === single.id).one_off_date === date, 'the one-off date is retained');

  const early = { ...single, id: id(3), start_time: '14:00', end_time: '15:00' };
  await suite.rejects(runImport([early, { ...single, id: id(4) }]), '23P01', 'an overlapping row rejects the batch');
  suite.check((await suite.rows(`select id from public.personal_schedule where id = '${early.id}'`)).length === 0,
    'a failure rolls back the preceding write');

  await suite.as(b);
  await suite.rejects(runImport([weekly]), '23505', 'a caller cannot overwrite a row belonging to another account');
  await suite.as(a);
  const updated = await runImport([{ ...weekly, title: 'Clase actualizada' }, single]);
  suite.check(updated.find((row) => row.id === weekly.id).title === 'Clase actualizada',
    'reimporting with the same identifiers updates the batch');

  console.log(`Calendar import: ${suite.checks} checks passed.`);
} catch (error) {
  console.error(error.code ?? '', error.message, error.where ?? '');
  process.exitCode = 1;
} finally {
  await suite.db.close();
}
