select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.id from devices d1_0 where d1_0.id=? for share of d1_0
select pf1_0.id from people_flags pf1_0 where pf1_0.id=? and pf1_0.author=? and pf1_0.moderation_hidden=false for update of pf1_0
