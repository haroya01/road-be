select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select n1_0.id,n1_0.body,n1_0.category,n1_0.created_at,n1_0.device_id,n1_0.line_id,n1_0.moderation_hidden,n1_0.parent_id,n1_0.station_id from notes n1_0 where n1_0.id=? for update of n1_0
select n1_0.id,n1_0.body,cast(null as char) from notes n1_0 where n1_0.id=? or n1_0.parent_id=? order by n1_0.id for update of n1_0
select mc1_0.target,mc1_0.case_number from moderation_cases mc1_0 where mc1_0.kind=? and mc1_0.target in (?,?) order by mc1_0.case_number for update of mc1_0
delete from notes where id=?
