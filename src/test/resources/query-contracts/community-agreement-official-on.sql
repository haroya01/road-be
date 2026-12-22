select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
insert into community_official_agreements(line_id,issued_at,device_id) values (?,?,?) as excluded(line_id,issued_at,device_id) on duplicate key update device_id=excluded.device_id
select count(*),count(case when oa1_0.device_id=? then 1 end)>0 from community_official_agreements oa1_0 where oa1_0.line_id=? and oa1_0.issued_at=?
