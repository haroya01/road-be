select d1_0.id,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select r1_0.target from reports r1_0 where r1_0.reporter=? and r1_0.kind=?
select n1_0.id,n1_0.body,n1_0.category,n1_0.created_at,n1_0.device_id,n1_0.line_id,n1_0.moderation_hidden,n1_0.parent_id,n1_0.station_id from notes n1_0 where n1_0.moderation_hidden=false and 1=1 and 1=1 and n1_0.parent_id is null order by n1_0.id desc limit ?
