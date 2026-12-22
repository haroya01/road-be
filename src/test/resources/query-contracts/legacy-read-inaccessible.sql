select d1_0.id,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select b1_0.blocked from blocks b1_0 where b1_0.blocker=?
select r1_0.target from reports r1_0 where r1_0.reporter=? and r1_0.kind=?
select n1_0.id from notes n1_0 where n1_0.moderation_hidden=false and n1_0.device_id not in (?) and n1_0.id not in (?) and n1_0.id=? and n1_0.parent_id is null
