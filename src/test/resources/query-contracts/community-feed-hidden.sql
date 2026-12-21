select d1_0.id,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select r1_0.target from reports r1_0 where r1_0.reporter=? and r1_0.kind=?
select cp1_0.device_id from community_posts cp1_0 where cp1_0.created_at<=? and cp1_0.expires_at>? and not(cp1_0.moderation_hidden) and 1=1 and 1=1 and not exists(select 1 from community_blocks cb1_0 where cb1_0.blocker=? and cb1_0.blocked=cp1_0.device_id) and cp1_0.id=? and cp1_0.parent_id is null and cp1_0.kind='murmur'
