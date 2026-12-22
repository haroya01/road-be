select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select cp1_0.post_number,cp1_0.created_at,cp1_0.expires_at from community_posts cp1_0 where cp1_0.device_id=? order by cp1_0.post_number desc limit ?
insert into community_posts (body,created_at,device_id,expires_at,kind,line_id,moderation_hidden,parent_id,post_number,status) values (?,?,?,?,?,?,?,?,?,?)
