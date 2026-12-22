select d1_0.id,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select r1_0.target from reports r1_0 where r1_0.reporter=? and r1_0.kind=?
select n1_0.id from notes n1_0 where n1_0.moderation_hidden=false and n1_0.device_id not in (?) and n1_0.id not in (?) and n1_0.id=? and n1_0.parent_id is null
select n1_0.id,n1_0.body,n1_0.category,n1_0.created_at,n1_0.device_id,n1_0.line_id,n1_0.moderation_hidden,n1_0.parent_id,n1_0.station_id from notes n1_0 where n1_0.moderation_hidden=false and n1_0.device_id not in (?) and n1_0.id not in (?) and n1_0.parent_id=? and n1_0.id>? order by n1_0.id limit ?
select d1_0.id,d1_0.nickname,d1_0.mark,d1_0.moderation_hidden from devices d1_0 where d1_0.id in (?,?)
select nl1_0.note_id,count(*),sum(case when nl1_0.device_id=? then 1 else 0 end) from note_likes nl1_0 where nl1_0.note_id in (?,?) group by nl1_0.note_id
select n1_0.parent_id,count(n1_0.id) from notes n1_0 where n1_0.moderation_hidden=false and n1_0.device_id not in (?) and n1_0.id not in (?) and n1_0.parent_id in (?) group by n1_0.parent_id
