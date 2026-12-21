select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select b1_0.created_at,b1_0.blocked from blocks b1_0 where b1_0.blocker=? and (b1_0.created_at<? or (b1_0.created_at=? and b1_0.blocked<?)) order by b1_0.created_at desc,b1_0.blocked desc limit ?
select d1_0.id,d1_0.nickname,d1_0.mark,d1_0.moderation_hidden from devices d1_0 where d1_0.id in (?)
