select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select n1_0.id,n1_0.body,n1_0.category,n1_0.created_at,n1_0.device_id,n1_0.line_id,n1_0.moderation_hidden,n1_0.parent_id,n1_0.station_id from notes n1_0 where n1_0.parent_id is null and n1_0.id=(select coalesce(n2_0.parent_id,n2_0.id) from notes n2_0 where n2_0.id=?) for update of n1_0
select n1_0.id,n1_0.body,n1_0.category,n1_0.created_at,n1_0.device_id,n1_0.line_id,n1_0.moderation_hidden,n1_0.parent_id,n1_0.station_id from notes n1_0 where n1_0.id=? and n1_0.parent_id=? for update of n1_0
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select r1_0.target from reports r1_0 where r1_0.reporter=? and r1_0.kind=?
insert into note_likes(note_id,device_id) values (?,?) as excluded(note_id,device_id) on duplicate key update device_id=excluded.device_id
select nl1_0.note_id,count(*),sum(case when nl1_0.device_id=? then 1 else 0 end) from note_likes nl1_0 where nl1_0.note_id in (?) group by nl1_0.note_id
