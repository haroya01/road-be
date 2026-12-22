select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
insert into winter_entries(device,event_id,version,stations,participating) values (?,?,?,?,true) as excluded(device,event_id,version,stations,participating) on duplicate key update participating=true
select we1_0.device,we1_0.event_id,we1_0.version,we1_0.featured,we1_0.participating,we1_0.stations,we1_0.winter_public from winter_entries we1_0 where (we1_0.device,we1_0.event_id,we1_0.version) in ((?,?,?))
update winter_entries set featured=?,stations=?,winter_public=? where device=? and event_id=? and version=?
select count(*),count(case when we1_0.stations>? then 1 end) from winter_entries we1_0 where we1_0.event_id=? and we1_0.version=? and we1_0.participating=true
