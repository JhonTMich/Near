import { freshDatabase, a, b, c, ab } from './schema_harness.mjs';

const t = await freshDatabase();
const { db, rows, check } = t;
const dateAt = (days, hours) => `(date_trunc('day', now()) + interval '${days} days ${hours} hours')`;

try {
  await t.as(a);
  const [proposal] = await rows(`insert into public.plan_proposals(recipient_id,title,starts_at,ends_at)
    values ('${b}','Café',${dateAt(2, 18)},${dateAt(2, 19)}) returning id`);
  await t.as(b);
  const [counter] = await rows(`select * from public.propose_plan_time('${proposal.id}',${dateAt(2, 19)},${dateAt(2, 20)})`);
  check(counter.id === proposal.id && counter.sender_id === b && counter.recipient_id === a,
    'A counterproposal keeps the original plan and reverses who can accept');
  await t.as(a);
  const [accepted] = await rows(`select * from public.answer_plan('${proposal.id}',true)`);
  const [requested] = await rows(`select * from public.propose_plan_time('${proposal.id}',${dateAt(3, 18)},${dateAt(3, 19)})`);
  check(requested.starts_at.getTime() === accepted.starts_at.getTime(),
    'The accepted time stays fixed while a change waits for approval');
  await t.as(b);
  const [moved] = await rows(`select * from public.answer_plan_time('${proposal.id}',true,${dateAt(3, 18)},${dateAt(3, 19)})`);
  check(moved.sender_schedule_id === accepted.sender_schedule_id && moved.recipient_schedule_id === accepted.recipient_schedule_id,
    'Changing the accepted plan updates both linked activities');
  check((await rows(`select start_time::text as starts from public.personal_schedule where id='${moved.sender_schedule_id}'`))[0].starts === '18:00:00',
    'The new time appears in the participant calendar');

  await t.as(a);
  await db.exec(`insert into public.connection_preferences(connection_id,owner_id,share_schedule,availability_only)
    values ('${ab}','${a}',false,true)`);
  await db.exec(`insert into public.personal_schedule(user_id, day_of_week,start_time,end_time,title,location,one_off_date,travel_minutes)
      values ('${a}',extract(isodow from current_date+1)::int,'10:00','11:00','Consulta privada','Dirección privada',current_date+1,25);
    insert into public.protected_time(day_of_week,start_time,end_time) values (0,'22:00','08:00')`);
  await t.as(b);
  check((await rows(`select title from public.personal_schedule where user_id='${a}'`)).length === 0,
    'Availability-only grants no activity rows');
  const [windows] = await rows(`select * from public.common_busy_windows('${a}')`);
  check(windows.busy.some(interval => interval.start.includes('09:35:00')),
    'Travel time is blocked in the shared availability');
  check(windows.busy.some(interval => interval.start.includes('22:00:00') && interval.end.includes('08:00:00')),
    'Overnight protected time is represented in both participants’ suggestions');
  check(!JSON.stringify(windows).includes('privada'), 'Only merged times leave the server');
  await t.as(c);
  check((await rows(`select * from public.common_busy_windows('${b}')`)).length === 0,
    'A person outside the connection cannot use the availability RPC');

  await t.as(a);
  const schedule = '20000000-0000-0000-0000-000000000001';
  const scheduleData = {
    id: schedule, day_of_week: 1, start_time: '14:00', end_time: '15:00', title: 'Semana A',
    location: '', modality: 'presencial', category: 'work', ends_next_day: false, cycle_week: 1,
  };
  const save = (current, baseline = {}) => db.query(
    'select public.apply_pending_schedule_edit($1, $2::jsonb, $3::jsonb)',
    [a, JSON.stringify([current]), JSON.stringify(baseline)]
  );
  await save(scheduleData);
  await save(scheduleData);
  check((await rows(`select id from public.personal_schedule where id='${schedule}'`)).length === 1,
    'Retrying a persisted offline edit is idempotent');
  await db.exec(`update public.personal_schedule set title='Cambio remoto' where id='${schedule}'`);
  await t.rejects(save({ ...scheduleData, title: 'Otro cambio' }, { [schedule]: scheduleData }), 'FM009',
    'An offline edit cannot overwrite a newer remote value');
  await db.exec(`insert into public.personal_schedule(user_id,day_of_week,start_time,end_time,title,location,cycle_week)
    values ('${a}',1,'14:00','15:00','Solo semana B','',2)`);
  await t.rejects(db.exec(`insert into public.personal_schedule(user_id,day_of_week,start_time,end_time,title,location)
    values ('${a}',1,'14:00','15:00','Todas las semanas','')`), '23P01',
    'Weekly activities overlap either alternating week, while A and B can share the same hours');

  const [group] = await rows(`insert into public.person_groups(name) values ('Amigos') returning id`);
  const poll = '30000000-0000-0000-0000-000000000001';
  await db.exec(`insert into public.person_group_members(group_id, member_id) values ('${group.id}','${b}');
    select public.create_group_plan_poll('${poll}','${group.id}','Reunión',array[${dateAt(2, 12)},${dateAt(3, 12)}],60);
    select public.vote_group_plan_poll('${poll}',1,true)`);
  await t.as(b);
  await db.exec(`select public.vote_group_plan_poll('${poll}',1,true); select public.vote_group_plan_poll('${poll}',2,true)`);
  const [results] = await rows('select public.group_plan_polls_for_me() as poll');
  check(results.poll.options.map(option => option.votes).join() === '2,1' && results.poll.options.every(option => option.selected),
    'Voters can choose multiple times and the host’s vote is counted');
  await t.as(c);
  await t.rejects(db.exec(`select public.vote_group_plan_poll('${poll}',1,true)`), '42501', 'Outsiders cannot vote');
  check((await rows('select public.group_plan_polls_for_me()')).length === 0, 'Outsiders cannot see group polls');
  await t.as(a);
  await db.exec(`delete from public.person_group_members where group_id='${group.id}' and member_id='${b}'`);
  await t.as(b);
  check((await rows('select public.group_plan_polls_for_me()')).length === 0, 'A removed group member loses access');
  console.log(`Coordination and schedule: ${t.checks} checks passed.`);
} finally {
  await db.close();
}
