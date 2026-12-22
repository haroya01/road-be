select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id,d1_0.nickname,d1_0.mark,d1_0.moderation_hidden from devices d1_0 where d1_0.mark=?
select dr1_0.updated_at from device_records dr1_0 where dr1_0.device=?
select b1_0.blocked from blocks b1_0 where (b1_0.blocker=? and b1_0.blocked=?) or (b1_0.blocker=? and b1_0.blocked=?)
select s1_0.id,s1_0.type_id from sightings s1_0 where s1_0.device_id=? order by s1_0.submitted_at desc,s1_0.id desc
