select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select dr1_0.revision from device_records dr1_0 where dr1_0.device=?
insert into device_records (journeys,revision,ridden,updated_at,visited,device) values (cast(? as json),?,cast(? as json),?,cast(? as json),?)
