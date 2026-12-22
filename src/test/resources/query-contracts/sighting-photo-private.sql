select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select s1_0.device_id from sightings s1_0 where s1_0.id=?
select d1_0.id,d1_0.nickname,d1_0.mark,d1_0.moderation_hidden from devices d1_0 where d1_0.id=?
select dr1_0.updated_at from device_records dr1_0 where dr1_0.device=?
