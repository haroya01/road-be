select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select s1_0.id from sightings s1_0 where s1_0.device_id=? and s1_0.submission_day=? and s1_0.daily_number=1 for update of s1_0
select s1_0.type_id from sightings s1_0 where s1_0.device_id=? and (s1_0.submission_day=? or s1_0.type_id=?)
insert into sightings (daily_number,device_id,submission_day,submitted_at,taken_at,type_id) values (?,?,?,?,?,?)
insert into sighting_photos (full_key,thumb_key,sighting) values (?,?,?)
