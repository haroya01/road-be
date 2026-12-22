select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select cp1_0.device_id from community_posts cp1_0 where cp1_0.id=? and not exists(select 1 from community_blocks cb1_0 where cb1_0.blocker=? and cb1_0.blocked=cp1_0.device_id)
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select r1_0.target from reports r1_0 where r1_0.reporter=? and r1_0.kind=?
select cp1_0.id,cp1_0.body,cp1_0.created_at,cp1_0.device_id,cp1_0.expires_at,cp1_0.kind,cp1_0.line_id,cp1_0.moderation_hidden,cp1_0.parent_id,cp1_0.post_number,cp1_0.status from community_posts cp1_0 where cp1_0.id=? for update of cp1_0
select cp1_0.post_number,cp1_0.created_at,cp1_0.expires_at from community_posts cp1_0 where cp1_0.device_id=? order by cp1_0.post_number desc limit ?
insert into community_posts (body,created_at,device_id,expires_at,kind,line_id,moderation_hidden,parent_id,post_number,status) values (?,?,?,?,?,?,?,?,?,?)
