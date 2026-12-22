select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select cp1_0.device_id from community_posts cp1_0 where cp1_0.id=? and not exists(select 1 from community_blocks cb1_0 where cb1_0.blocker=? and cb1_0.blocked=cp1_0.device_id)
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select r1_0.target from reports r1_0 where r1_0.reporter=? and r1_0.kind=?
