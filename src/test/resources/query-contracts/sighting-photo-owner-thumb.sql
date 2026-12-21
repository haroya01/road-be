select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select s1_0.device_id from sightings s1_0 where s1_0.id=?
select p1_0.thumb_key from sighting_photos p1_0 where p1_0.sighting=?
