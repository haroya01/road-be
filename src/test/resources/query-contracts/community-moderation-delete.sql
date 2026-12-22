select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select cp1_0.id,cp1_0.body,cp1_0.created_at,cp1_0.device_id,cp1_0.expires_at,cp1_0.kind,cp1_0.line_id,cp1_0.moderation_hidden,cp1_0.parent_id,cp1_0.post_number,cp1_0.status from community_posts cp1_0 where cp1_0.id=? for update of cp1_0
select cp1_0.id,cp1_0.body,cast(null as char) from community_posts cp1_0 where cp1_0.id=? or cp1_0.parent_id=? order by cp1_0.id for update of cp1_0
select mc1_0.target,mc1_0.case_number from moderation_cases mc1_0 where mc1_0.kind=? and mc1_0.target in (?,?) order by mc1_0.case_number for update of mc1_0
delete from community_posts where id=?
