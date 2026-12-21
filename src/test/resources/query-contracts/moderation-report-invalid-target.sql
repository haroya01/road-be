select d1_0.id,d1_0.nickname,d1_0.mark from devices d1_0 where d1_0.token_hash=?
select d1_0.mark,d1_0.nickname,d1_0.moderation_hidden from devices d1_0 where d1_0.mark=? for update of d1_0
